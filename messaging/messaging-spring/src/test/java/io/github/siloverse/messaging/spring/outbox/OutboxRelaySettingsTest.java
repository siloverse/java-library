package io.github.siloverse.messaging.spring.outbox;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboxRelaySettingsTest {

    @Test
    void testDefaultPollsEverySecondInBatchesOfFiveHundred() {
        assertThat(OutboxRelaySettings.DEFAULT.pollInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(OutboxRelaySettings.DEFAULT.batchSize()).isEqualTo(500);
    }

    @Test
    void testIntervalAloneKeepsTheDefaultBatchSize() {
        var settings = new OutboxRelaySettings(Duration.ofMillis(200));

        assertThat(settings.pollInterval()).isEqualTo(Duration.ofMillis(200));
        assertThat(settings.batchSize()).isEqualTo(OutboxRelaySettings.DEFAULT_BATCH_SIZE);
    }

    @Test
    void testBatchSizeBelowOneIsRefused() {
        assertThatThrownBy(() -> new OutboxRelaySettings(Duration.ofSeconds(1), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batchSize must be at least 1");
    }

    @Test
    void testIntervalMustBePositive() {
        assertThatThrownBy(() -> new OutboxRelaySettings(Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pollInterval must be positive");
    }
}
