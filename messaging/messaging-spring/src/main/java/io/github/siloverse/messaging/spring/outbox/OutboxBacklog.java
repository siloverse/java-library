package io.github.siloverse.messaging.spring.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Objects;

public class OutboxBacklog {

    private static final String COUNT_SQL = """
            SELECT count(*)
            FROM messaging_outbox
            WHERE published_at IS NULL
            """;

    private static final String OLDEST_AGE_SQL = """
            SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)
            FROM messaging_outbox
            WHERE published_at IS NULL
            """;

    private final JdbcTemplate jdbcTemplate;

    public OutboxBacklog(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    public long unpublished() {
        Long count = jdbcTemplate.queryForObject(COUNT_SQL, Long.class);
        return count == null ? 0 : count;
    }

    public double oldestUnpublishedAgeSeconds() {
        Double age = jdbcTemplate.queryForObject(OLDEST_AGE_SQL, Double.class);
        return age == null ? 0 : age;
    }
}