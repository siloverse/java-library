package io.github.siloverse.messaging.flyway;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class MessagingSchemaMigrationTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static DataSource dataSource;

    @BeforeAll
    static void startDatabase() {
        postgres.start();
        var source = new PGSimpleDataSource();
        source.setUrl(postgres.getJdbcUrl());
        source.setUser(postgres.getUsername());
        source.setPassword(postgres.getPassword());
        dataSource = source;
    }

    @BeforeEach
    void emptyDatabase() {
        execute("DROP SCHEMA IF EXISTS public CASCADE");
        execute("DROP SCHEMA IF EXISTS ledger CASCADE");
        execute("CREATE SCHEMA public");
    }

    @Test
    void testAFreshDatabaseGetsBothTablesTheIndexAndTheLibrarysOwnHistory() {
        new MessagingSchemaMigration(dataSource).migrate();

        assertThat(tables("public")).containsExactlyInAnyOrder(
                "messaging_outbox", "messaging_inbox", "messaging_schema_history");
        assertThat(indexes("public")).contains("messaging_outbox_unpublished");
        assertThat(appliedVersions("public")).containsExactly("1", "2", "3");
    }

    @Test
    void testRunningItAgainAppliesNothingNew() {
        new MessagingSchemaMigration(dataSource).migrate();

        assertThatCode(() -> new MessagingSchemaMigration(dataSource).migrate()).doesNotThrowAnyException();

        assertThat(appliedVersions("public")).containsExactly("1", "2", "3");
    }

    @Test
    void testADatabaseWhoseOutboxWasCreatedByHandKeepsItsRowsAndIsBroughtUpToDate() {
        execute("""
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
        execute("""
                INSERT INTO messaging_outbox (message_id, message_type, headers, payload)
                SELECT gen_random_uuid(), 'ledger.transfer-booked', '{}'::jsonb, 'x'::bytea FROM generate_series(1, 4)
                """);

        new MessagingSchemaMigration(dataSource).migrate();

        assertThat(query("SELECT count(*)::text FROM messaging_outbox")).containsExactly("4");
        assertThat(tables("public")).contains("messaging_inbox");
        assertThat(indexes("public")).contains("messaging_outbox_unpublished");
    }

    @Test
    void testTheApplicationsOwnFlywayHistoryIsLeftAloneAndTheSameVersionNumbersDoNotCollide() {
        execute("CREATE TABLE accounts (id BIGINT PRIMARY KEY)");
        Flyway.configure().dataSource(dataSource).baselineOnMigrate(true).baselineVersion("3")
                .locations("classpath:no-such-location").load().migrate();
        var applicationHistoryBefore = query("SELECT version FROM flyway_schema_history ORDER BY installed_rank");

        new MessagingSchemaMigration(dataSource).migrate();

        assertThat(query("SELECT version FROM flyway_schema_history ORDER BY installed_rank"))
                .as("the application is at its own version 3; the library added nothing to that table")
                .isEqualTo(applicationHistoryBefore);
        assertThat(appliedVersions("public")).as("the library's versions 1 to 3, in its own table")
                .containsExactly("1", "2", "3");
    }

    @Test
    void testANamedSchemaGetsTheTablesAndTheHistoryAndTheDefaultSchemaGetsNothing() {
        new MessagingSchemaMigration(dataSource, "ledger").migrate();

        assertThat(tables("ledger")).containsExactlyInAnyOrder(
                "messaging_outbox", "messaging_inbox", "messaging_schema_history");
        assertThat(indexes("ledger")).contains("messaging_outbox_unpublished");
        assertThat(tables("public")).isEmpty();
    }

    @Test
    void testTwoSchemasInOneDatabaseEachGetTheirOwnOutbox() {
        new MessagingSchemaMigration(dataSource, "ledger").migrate();
        new MessagingSchemaMigration(dataSource).migrate();

        assertThat(tables("ledger")).contains("messaging_outbox");
        assertThat(tables("public")).contains("messaging_outbox");
    }

    private List<String> appliedVersions(String schema) {
        return query("SELECT version FROM " + schema + "." + MessagingSchemaMigration.HISTORY_TABLE
                + " WHERE version IS NOT NULL AND type = 'SQL' ORDER BY installed_rank");
    }

    private List<String> tables(String schema) {
        return query("SELECT tablename FROM pg_tables WHERE schemaname = '" + schema + "'");
    }

    private List<String> indexes(String schema) {
        return query("SELECT indexname FROM pg_indexes WHERE schemaname = '" + schema + "'");
    }

    private static void execute(String sql) {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> query(String sql) {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            var values = new ArrayList<String>();
            while (rows.next()) {
                values.add(rows.getString(1));
            }
            return values;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
