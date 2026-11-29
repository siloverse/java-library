package io.github.siloverse.messaging.spring.retention;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.Objects;

/**
 * Deletes rows that have done their job: outbox rows that were published, and inbox rows that are older than any
 * duplicate that could still arrive. Without it both tables only grow.
 *
 * <p>Each call works in batches, one small {@code DELETE} per batch, until fewer rows than a batch were removed. That
 * keeps every statement short: no long lock, no single huge delete.
 *
 * <p>An application that created only the outbox table (no deduplicating consumer) has no inbox table; the inbox is
 * then skipped, not treated as an error.
 */
public class MessagingCleanup {

    private static final Logger log = LoggerFactory.getLogger(MessagingCleanup.class);

    private static final String DELETE_PUBLISHED_OUTBOX_SQL = """
            DELETE FROM messaging_outbox
            WHERE id IN (
                SELECT id
                FROM messaging_outbox
                WHERE published_at IS NOT NULL
                  AND published_at < now() - (? * interval '1 second')
                ORDER BY id
                LIMIT ?
            )
            """;

    private static final String DELETE_PROCESSED_INBOX_SQL = """
            DELETE FROM messaging_inbox
            WHERE (consumer_id, message_id) IN (
                SELECT consumer_id, message_id
                FROM messaging_inbox
                WHERE processed_at < now() - (? * interval '1 second')
                LIMIT ?
            )
            """;

    private static final String INBOX_EXISTS_SQL = "SELECT to_regclass('messaging_inbox') IS NOT NULL";

    private final JdbcTemplate jdbcTemplate;
    private final MessagingRetentionSettings settings;

    public MessagingCleanup(JdbcTemplate jdbcTemplate, MessagingRetentionSettings settings) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
    }

    /** One full pass over both tables. */
    public void runOnce() {
        long outboxRows = deletePublishedOutboxRows();
        long inboxRows = deleteProcessedInboxRows();
        if (outboxRows > 0 || inboxRows > 0) {
            log.info("Messaging cleanup removed {} published outbox row(s) and {} inbox row(s)", outboxRows, inboxRows);
        }
    }

    /** @return how many rows were removed; 0 when outbox rows are kept forever */
    public long deletePublishedOutboxRows() {
        if (settings.outboxRetention() == null) {
            return 0;
        }
        return deleteInBatches(DELETE_PUBLISHED_OUTBOX_SQL, settings.outboxRetention());
    }

    /** @return how many rows were removed; 0 when inbox rows are kept forever or there is no inbox table */
    public long deleteProcessedInboxRows() {
        if (settings.inboxRetention() == null || !inboxExists()) {
            return 0;
        }
        return deleteInBatches(DELETE_PROCESSED_INBOX_SQL, settings.inboxRetention());
    }

    private long deleteInBatches(String sql, Duration retention) {
        long total = 0;
        int deleted;
        do {
            deleted = jdbcTemplate.update(sql, retention.toSeconds(), settings.batchSize());
            total += deleted;
        } while (deleted == settings.batchSize());
        return total;
    }

    private boolean inboxExists() {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(INBOX_EXISTS_SQL, Boolean.class));
    }
}
