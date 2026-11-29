package io.github.siloverse.messaging.flyway;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * Creates and upgrades the library's own tables ({@code messaging_outbox}, {@code messaging_inbox})
 * in the application's database, from the scripts shipped in the {@code messaging-spring} jar.
 *
 * <p>It keeps its own history table, {@value #HISTORY_TABLE}, so the library's versions never meet
 * the application's own migrations. Every shipped script is "if not exists", so it is safe to run
 * against a database whose tables were created by hand from an earlier version of the scripts.
 *
 * <p>Declare one per {@code DataSource} that holds an outbox, and let Spring run it at startup:
 * {@code @Bean(initMethod = "migrate")}. The outbox relay starts after all beans are initialized,
 * so the tables are there first.
 */
public class MessagingSchemaMigration {

    public static final String LOCATION = "classpath:io/github/siloverse/messaging/db/postgres";
    public static final String HISTORY_TABLE = "messaging_schema_history";

    private final DataSource dataSource;
    private final String schema;

    /** Uses the connection's default schema. */
    public MessagingSchemaMigration(DataSource dataSource) {
        this(dataSource, null);
    }

    /** @param schema the schema that holds the application's tables, or null for the connection's default */
    public MessagingSchemaMigration(DataSource dataSource, String schema) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.schema = schema;
    }

    public void migrate() {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(dataSource)
                .locations(LOCATION)
                .table(HISTORY_TABLE)
                .baselineOnMigrate(true)
                .baselineVersion("0");
        if (schema != null) {
            configuration.schemas(schema);
        }
        configuration.load().migrate();
    }
}
