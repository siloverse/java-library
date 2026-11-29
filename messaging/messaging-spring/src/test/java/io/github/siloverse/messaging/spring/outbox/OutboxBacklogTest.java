package io.github.siloverse.messaging.spring.outbox;

import io.github.siloverse.messaging.core.transport.Envelope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxBacklogTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static JdbcTemplate jdbcTemplate;
    static JdbcOutboxWriter writer;

    OutboxBacklog backlog;

    @BeforeAll
    static void startDatabaseAndApplySchema() {
        postgres.start();
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        jdbcTemplate.execute(shippedDdl());
        writer = new JdbcOutboxWriter(jdbcTemplate, new ObjectMapper());
    }

    @BeforeEach
    void setup() {
        jdbcTemplate.execute("TRUNCATE messaging_outbox");
        backlog = new OutboxBacklog(jdbcTemplate);
    }

    @Test
    void testAnEmptyOutboxHasNoBacklogAndNoAge() {
        assertThat(backlog.unpublished()).isZero();
        assertThat(backlog.oldestUnpublishedAgeSeconds()).isZero();
    }

    @Test
    void testOnlyUnpublishedRowsAreCounted() {
        var published = pending();
        pending();
        pending();
        jdbcTemplate.update("UPDATE messaging_outbox SET published_at = now() WHERE message_id = ?", published);

        assertThat(backlog.unpublished()).isEqualTo(2);
    }

    @Test
    void testAgeIsThatOfTheOldestUnpublishedRow() {
        var old = pending();
        var older = pending();
        pending();
        jdbcTemplate.update("UPDATE messaging_outbox SET created_at = now() - interval '90 seconds' WHERE message_id = ?", old);
        jdbcTemplate.update("UPDATE messaging_outbox SET created_at = now() - interval '5 minutes' WHERE message_id = ?", older);

        assertThat(backlog.oldestUnpublishedAgeSeconds()).isBetween(300.0, 310.0);
    }

    @Test
    void testAPublishedRowDoesNotCountAsTheOldest() {
        var publishedLongAgo = pending();
        var waiting = pending();
        jdbcTemplate.update("UPDATE messaging_outbox SET created_at = now() - interval '1 hour', published_at = now() WHERE message_id = ?", publishedLongAgo);
        jdbcTemplate.update("UPDATE messaging_outbox SET created_at = now() - interval '20 seconds' WHERE message_id = ?", waiting);

        assertThat(backlog.oldestUnpublishedAgeSeconds()).isBetween(20.0, 30.0);
    }

    private UUID pending() {
        var envelope = new Envelope(UUID.randomUUID(), "order-silo.order-confirmed",
                Map.of("content-type", "test/fake"), "payload".getBytes(StandardCharsets.UTF_8));
        writer.append(envelope);
        return envelope.messageId();
    }

    private static String shippedDdl() {
        try (var ddl = OutboxBacklogTest.class
                .getResourceAsStream("/io/github/siloverse/messaging/outbox-postgres.sql")) {
            return new String(ddl.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
