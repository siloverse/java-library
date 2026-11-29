package io.github.siloverse.messaging.spring.retention;

import io.github.siloverse.messaging.core.transport.MessageTransport;
import io.github.siloverse.messaging.spring.ShippedSchema;
import io.github.siloverse.messaging.spring.config.MessagingLifecycle;
import io.github.siloverse.messaging.spring.outbox.OutboxRelay;
import io.github.siloverse.messaging.spring.outbox.OutboxRelaySettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MessagingCleanupTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void startDatabase() {
        postgres.start();
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    @BeforeEach
    void freshSchema() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS messaging_outbox, messaging_inbox");
        ShippedSchema.apply(jdbcTemplate);
    }

    private static MessagingRetentionSettings keep(Duration outbox, Duration inbox, int batchSize) {
        return new MessagingRetentionSettings(outbox, inbox, batchSize, Duration.ofHours(1));
    }

    @Test
    void testPublishedRowsOlderThanTheRetentionAreDeletedAndNewerOnesStay() {
        outboxRows(5, "now() - interval '8 days'");
        outboxRows(3, "now() - interval '6 days'");
        var cleanup = new MessagingCleanup(jdbcTemplate, keep(Duration.ofDays(7), null, 1_000));

        long deleted = cleanup.deletePublishedOutboxRows();

        assertThat(deleted).isEqualTo(5);
        assertThat(count("messaging_outbox")).isEqualTo(3);
    }

    @Test
    void testAnUnpublishedRowIsNeverDeletedHoweverOldItIs() {
        jdbcTemplate.update("""
                INSERT INTO messaging_outbox (message_id, message_type, headers, payload, created_at)
                SELECT gen_random_uuid(), 'order-silo.order-confirmed', '{}'::jsonb, 'x'::bytea, now() - interval '90 days'
                FROM generate_series(1, 4)
                """);
        var cleanup = new MessagingCleanup(jdbcTemplate, keep(Duration.ofDays(7), null, 1_000));

        long deleted = cleanup.deletePublishedOutboxRows();

        assertThat(deleted).isZero();
        assertThat(count("messaging_outbox")).as("a message that was never sent is not garbage").isEqualTo(4);
    }

    @Test
    void testABacklogLargerThanABatchIsRemovedInSeveralBatches() {
        outboxRows(2_500, "now() - interval '30 days'");
        outboxRows(7, "now()");
        var cleanup = new MessagingCleanup(jdbcTemplate, keep(Duration.ofDays(7), null, 1_000));

        long deleted = cleanup.deletePublishedOutboxRows();

        assertThat(deleted).as("1000 + 1000 + 500").isEqualTo(2_500);
        assertThat(count("messaging_outbox")).isEqualTo(7);
    }

    @Test
    void testWithoutARetentionNothingIsDeleted() {
        outboxRows(5, "now() - interval '400 days'");
        inboxRows(5, "now() - interval '400 days'");
        var cleanup = new MessagingCleanup(jdbcTemplate, MessagingRetentionSettings.keepForever());

        cleanup.runOnce();

        assertThat(count("messaging_outbox")).isEqualTo(5);
        assertThat(count("messaging_inbox")).isEqualTo(5);
    }

    @Test
    void testInboxRowsOlderThanTheirOwnRetentionAreDeleted() {
        inboxRows(6, "now() - interval '31 days'");
        inboxRows(2, "now() - interval '8 days'");
        var cleanup = new MessagingCleanup(jdbcTemplate, keep(Duration.ofDays(7), Duration.ofDays(30), 4));

        long deleted = cleanup.deleteProcessedInboxRows();

        assertThat(deleted).isEqualTo(6);
        assertThat(count("messaging_inbox")).as("8 days is past the outbox retention but not the inbox's").isEqualTo(2);
    }

    @Test
    void testAnApplicationWithoutAnInboxTableIsCleanedWithoutAnError() {
        jdbcTemplate.execute("DROP TABLE messaging_inbox");
        outboxRows(3, "now() - interval '8 days'");
        var cleanup = new MessagingCleanup(jdbcTemplate, MessagingRetentionSettings.DEFAULT);

        cleanup.runOnce();

        assertThat(count("messaging_outbox")).isZero();
    }

    @Test
    void testTheLifecycleRunsTheCleanupOnItsOwnWithoutAnyoneCallingIt() throws InterruptedException {
        outboxRows(4, "now() - interval '8 days'");
        var settings = new MessagingRetentionSettings(Duration.ofDays(7), null, 1_000, Duration.ofMillis(100));
        MessageTransport nowhere = envelope -> { };
        var lifecycle = new MessagingLifecycle(
                new OutboxRelay(jdbcTemplate, nowhere, new ObjectMapper()), OutboxRelaySettings.DEFAULT,
                List.of(), List.of(), new MessagingCleanup(jdbcTemplate, settings), settings);

        lifecycle.start();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (count("messaging_outbox") > 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(count("messaging_outbox")).isZero();
        } finally {
            lifecycle.stop();
        }
    }

    private void outboxRows(int rows, String publishedAt) {
        jdbcTemplate.update("""
                INSERT INTO messaging_outbox (message_id, message_type, headers, payload, published_at)
                SELECT gen_random_uuid(), 'order-silo.order-confirmed', '{}'::jsonb, 'x'::bytea, %s
                FROM generate_series(1, ?)
                """.formatted(publishedAt), rows);
    }

    private void inboxRows(int rows, String processedAt) {
        jdbcTemplate.update("""
                INSERT INTO messaging_inbox (consumer_id, message_id, processed_at)
                SELECT 'order-recorder', gen_random_uuid(), %s
                FROM generate_series(1, ?)
                """.formatted(processedAt), rows);
    }

    private long count(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Long.class);
        return count == null ? 0 : count;
    }
}
