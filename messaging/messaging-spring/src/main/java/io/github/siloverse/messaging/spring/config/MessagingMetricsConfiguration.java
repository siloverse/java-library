package io.github.siloverse.messaging.spring.config;

import io.github.siloverse.messaging.spring.outbox.OutboxBacklog;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class MessagingMetricsConfiguration {
    public static final String UNPUBLISHED = "messaging.outbox.unpublished";
    public static final String OLDEST_AGE = "messaging.outbox.oldest.unpublished.age";

    @Bean
    OutboxBacklog outboxBacklog(JdbcTemplate jdbcTemplate) {
        return new OutboxBacklog(jdbcTemplate);
    }

    @Bean
    MeterBinder outboxBacklogMetrics(OutboxBacklog outboxBacklog) {
        return registry -> {
            Gauge.builder(UNPUBLISHED, outboxBacklog, OutboxBacklog::unpublished)
                    .description("Outbox rows not yet sent to the broker")
                    .register(registry);

            Gauge.builder(OLDEST_AGE, outboxBacklog, OutboxBacklog::oldestUnpublishedAgeSeconds)
                    .description("How long the oldest unsent outbox row has waited")
                    .baseUnit("seconds")
                    .register(registry);
        };
    }
}
