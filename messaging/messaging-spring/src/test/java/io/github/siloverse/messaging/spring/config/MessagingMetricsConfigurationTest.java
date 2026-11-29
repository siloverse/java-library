package io.github.siloverse.messaging.spring.config;

import io.github.siloverse.messaging.core.transport.Envelope;
import io.github.siloverse.messaging.spring.outbox.JdbcOutboxWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Import;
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

class MessagingMetricsConfigurationTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void startDatabaseAndApplySchema() {
        postgres.start();
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        jdbcTemplate.execute(shippedDdl());
    }

    @BeforeEach
    void threeRowsWaitingTheOldestForTwoMinutes() {
        jdbcTemplate.execute("TRUNCATE messaging_outbox");
        var writer = new JdbcOutboxWriter(jdbcTemplate, new ObjectMapper());
        UUID oldest = null;
        for (int i = 0; i < 3; i++) {
            var envelope = new Envelope(UUID.randomUUID(), "order-silo.order-confirmed",
                    Map.of("content-type", "test/fake"), "payload".getBytes(StandardCharsets.UTF_8));
            writer.append(envelope);
            if (oldest == null) {
                oldest = envelope.messageId();
            }
        }
        jdbcTemplate.update("UPDATE messaging_outbox SET created_at = now() - interval '2 minutes' WHERE message_id = ?", oldest);
    }

    @Test
    void testContextStartsWithoutAnyMeterRegistry() {
        try (var context = contextWithJdbcTemplate()) {
            assertThat(context.getBeansOfType(MeterRegistry.class)).isEmpty();
            assertThat(context.getBeansOfType(MeterBinder.class)).hasSize(1);
        }
    }

    @Test
    void testBinderRegistersBothGaugesAndTheyReadTheOutbox() {
        try (var context = contextWithJdbcTemplate()) {
            var registry = new SimpleMeterRegistry();

            context.getBean(MeterBinder.class).bindTo(registry);

            assertThat(registry.get(MessagingMetricsConfiguration.UNPUBLISHED).gauge().value()).isEqualTo(3.0);
            assertThat(registry.get(MessagingMetricsConfiguration.OLDEST_AGE).gauge().value()).isBetween(120.0, 130.0);
        }
    }

    @Test
    void testGaugesFollowTheOutboxEachTimeTheyAreRead() {
        try (var context = contextWithJdbcTemplate()) {
            var registry = new SimpleMeterRegistry();
            context.getBean(MeterBinder.class).bindTo(registry);
            var unpublished = registry.get(MessagingMetricsConfiguration.UNPUBLISHED).gauge();
            assertThat(unpublished.value()).isEqualTo(3.0);

            jdbcTemplate.update("UPDATE messaging_outbox SET published_at = now()");

            assertThat(unpublished.value()).isZero();
            assertThat(registry.get(MessagingMetricsConfiguration.OLDEST_AGE).gauge().value()).isZero();
        }
    }

    @Test
    void testAsyncConfigurationBringsTheMetricsConfigurationWithIt() {
        var imported = AsyncMessagingConfiguration.class.getAnnotation(Import.class);

        assertThat(imported).as("applications import AsyncMessagingConfiguration only").isNotNull();
        assertThat(imported.value()).contains(MessagingMetricsConfiguration.class);
    }

    private static AnnotationConfigApplicationContext contextWithJdbcTemplate() {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(JdbcTemplate.class, () -> jdbcTemplate);
        context.register(MessagingMetricsConfiguration.class);
        context.refresh();
        return context;
    }

    private static String shippedDdl() {
        try (var ddl = MessagingMetricsConfigurationTest.class
                .getResourceAsStream("/io/github/siloverse/messaging/outbox-postgres.sql")) {
            return new String(ddl.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
