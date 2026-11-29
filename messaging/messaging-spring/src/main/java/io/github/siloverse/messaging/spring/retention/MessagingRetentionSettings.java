package io.github.siloverse.messaging.spring.retention;

import java.time.Duration;
import java.util.Objects;

/**
 * How long the library keeps rows that have done their job, and how it removes them. Optional: when the application
 * provides no bean of this type, {@link #DEFAULT} applies.
 *
 * <p>{@code outboxRetention}: a published outbox row is deleted this long after it was published. An unpublished row is
 * never deleted, whatever its age. {@code inboxRetention}: an inbox row is deleted this long after it was written; keep
 * it longer than any duplicate can still arrive, because a duplicate that arrives after its row is gone is processed
 * again. {@code null} for either means: keep forever.
 *
 * <p>Rows are deleted in batches of {@code batchSize}, one small statement each, every {@code interval}.
 */
public record MessagingRetentionSettings(
        Duration outboxRetention,
        Duration inboxRetention,
        int batchSize,
        Duration interval
) {

    public static final MessagingRetentionSettings DEFAULT = new MessagingRetentionSettings(
            Duration.ofDays(7),
            Duration.ofDays(30),
            1_000,
            Duration.ofHours(1)
    );

    public MessagingRetentionSettings {
        Objects.requireNonNull(interval, "interval must not be null");
        requirePositive(outboxRetention, "outboxRetention");
        requirePositive(inboxRetention, "inboxRetention");
        requirePositive(interval, "interval");
        if (batchSize < 1) {
            throw new IllegalArgumentException(
                    "batchSize must be at least 1, was " + batchSize
                            + ". It is the most rows one delete statement removes, e.g. 1000.");
        }
    }

    /** Nothing is ever deleted: for an application that cleans the tables itself, or wants to keep everything. */
    public static MessagingRetentionSettings keepForever() {
        return new MessagingRetentionSettings(null, null, DEFAULT.batchSize(), DEFAULT.interval());
    }

    private static void requirePositive(Duration value, String name) {
        if (value != null && (value.isZero() || value.isNegative())) {
            throw new IllegalArgumentException(name + " must be positive, was " + value
                    + ". Use null to keep rows forever.");
        }
    }
}
