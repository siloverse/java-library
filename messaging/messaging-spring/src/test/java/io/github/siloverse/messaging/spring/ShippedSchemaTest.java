package io.github.siloverse.messaging.spring;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ShippedSchemaTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void startDatabase() {
        postgres.start();
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    @BeforeEach
    void emptyDatabase() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS messaging_outbox, messaging_inbox");
    }

    @Test
    void testScriptsAreNumberedWithoutGapsFromOne() {
        assertThat(ShippedSchema.scripts()).extracting(ShippedSchema::version).containsExactly(1, 2, 3);
    }

    @Test
    void testAFreshDatabaseGetsBothTablesAndTheIndex() {
        ShippedSchema.apply(jdbcTemplate);

        assertThat(tables()).containsExactlyInAnyOrder("messaging_inbox", "messaging_outbox");
        assertThat(indexes("messaging_outbox")).contains("messaging_outbox_unpublished");
    }

    @Test
    void testApplyingTheScriptsAgainChangesNothingAndFailsNowhere() {
        ShippedSchema.apply(jdbcTemplate);
        insertOutboxRows(3, false);

        ShippedSchema.apply(jdbcTemplate);

        assertThat(count("messaging_outbox")).isEqualTo(3);
        assertThat(indexes("messaging_outbox")).contains("messaging_outbox_unpublished");
    }

    @Test
    void testADatabaseThatAlreadyHasTheOutboxKeepsItsRowsAndGainsTheInboxAndTheIndex() {
        jdbcTemplate.execute("""
                CREATE TABLE messaging_outbox
                (
                    id           BIGSERIAL PRIMARY KEY,
                    message_id   UUID         NOT NULL,
                    message_type VARCHAR(255) NOT NULL,
                    headers      JSONB        NOT NULL,
                    payload      BYTEA        NOT NULL,
                    published_at TIMESTAMPTZ  NULL,
                    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                )
                """);
        insertOutboxRows(5, true);
        insertOutboxRows(2, false);
        assertThat(indexes("messaging_outbox")).doesNotContain("messaging_outbox_unpublished");

        ShippedSchema.apply(jdbcTemplate);

        assertThat(count("messaging_outbox")).as("nothing an application already stored is touched").isEqualTo(7);
        assertThat(tables()).contains("messaging_inbox");
        assertThat(indexes("messaging_outbox")).contains("messaging_outbox_unpublished");
    }

    @Test
    void testTheIndexHoldsOnlyTheRowsStillWaiting() {
        ShippedSchema.apply(jdbcTemplate);
        insertOutboxRows(2_000, true);
        insertOutboxRows(4, false);
        jdbcTemplate.execute("ANALYZE messaging_outbox");

        Long entries = jdbcTemplate.queryForObject(
                "SELECT reltuples::bigint FROM pg_class WHERE relname = 'messaging_outbox_unpublished'", Long.class);

        assertThat(entries).as("2,004 rows in the table, 4 of them unpublished").isEqualTo(4);
    }

    @Test
    void testTheRelaysQueryReadsThroughTheIndexAndNotTheWholeTable() {
        ShippedSchema.apply(jdbcTemplate);
        insertOutboxRows(5_000, true);
        insertOutboxRows(3, false);
        jdbcTemplate.execute("ANALYZE messaging_outbox");

        List<String> plan = jdbcTemplate.queryForList("""
                EXPLAIN
                SELECT id, message_id, message_type, headers, payload
                FROM messaging_outbox
                WHERE published_at IS NULL
                ORDER BY id
                LIMIT 500
                """, String.class);

        assertThat(String.join("\n", plan))
                .contains("messaging_outbox_unpublished")
                .doesNotContain("Seq Scan")
                .as("the index is already in id order").doesNotContain("Sort");
    }

    private void insertOutboxRows(int rows, boolean published) {
        jdbcTemplate.update("""
                INSERT INTO messaging_outbox (message_id, message_type, headers, payload, published_at)
                SELECT gen_random_uuid(), 'order-silo.order-confirmed', '{}'::jsonb, 'x'::bytea, ?::timestamptz
                FROM generate_series(1, ?)
                """, published ? "2026-01-01T00:00:00Z" : null, rows);
    }

    private List<String> tables() {
        return jdbcTemplate.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename LIKE 'messaging_%'",
                String.class);
    }

    private List<String> indexes(String table) {
        return jdbcTemplate.queryForList("SELECT indexname FROM pg_indexes WHERE tablename = ?", String.class, table);
    }

    private long count(String table) {
        Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Long.class);
        return count == null ? 0 : count;
    }
}
