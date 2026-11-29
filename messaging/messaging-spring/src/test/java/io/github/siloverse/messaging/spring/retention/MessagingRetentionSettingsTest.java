package io.github.siloverse.messaging.spring.retention;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MessagingRetentionSettingsTest {

    @Test
    void testDefaultKeepsTheOutboxAWeekAndTheInboxAMonth() {
        var settings = MessagingRetentionSettings.DEFAULT;

        assertThat(settings.outboxRetention()).isEqualTo(Duration.ofDays(7));
        assertThat(settings.inboxRetention()).isEqualTo(Duration.ofDays(30));
        assertThat(settings.batchSize()).isEqualTo(1_000);
        assertThat(settings.interval()).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void testKeepForeverHasNoRetentionAtAll() {
        var settings = MessagingRetentionSettings.keepForever();

        assertThat(settings.outboxRetention()).isNull();
        assertThat(settings.inboxRetention()).isNull();
    }

    @Test
    void testARetentionOfZeroOrLessIsRefusedAndPointsAtNull() {
        assertThatThrownBy(() -> new MessagingRetentionSettings(Duration.ZERO, null, 10, Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outboxRetention must be positive")
                .hasMessageContaining("null to keep rows forever");
        assertThatThrownBy(() -> new MessagingRetentionSettings(null, Duration.ofDays(-1), 10, Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inboxRetention must be positive");
    }

    @Test
    void testBatchSizeAndIntervalMustBePositive() {
        assertThatThrownBy(() -> new MessagingRetentionSettings(null, null, 0, Duration.ofHours(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batchSize must be at least 1");
        assertThatThrownBy(() -> new MessagingRetentionSettings(null, null, 10, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("interval must be positive");
    }
}
