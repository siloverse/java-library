package io.github.siloverse.messaging.spring.config;

import io.github.siloverse.messaging.core.transport.Envelope;
import io.github.siloverse.messaging.core.transport.MessageTransport;
import io.github.siloverse.messaging.spring.outbox.JdbcOutboxWriter;
import io.github.siloverse.messaging.spring.outbox.OutboxRelaySettings;
import io.github.siloverse.messaging.spring.tracing.HeaderReadingPropagator;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.micrometer.tracing.test.simple.SimpleTracer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxRelayBeanTest {

    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static JdbcTemplate jdbcTemplate;

    final List<Envelope> sent = new ArrayList<>();
    final MessageTransport transport = sent::add;

    @BeforeAll
    static void startDatabaseAndApplySchema() {
        postgres.start();
        jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        jdbcTemplate.execute(shippedDdl());
    }

    @BeforeEach
    void fiveRowsWaiting() {
        jdbcTemplate.execute("TRUNCATE messaging_outbox");
        var writer = new JdbcOutboxWriter(jdbcTemplate, new ObjectMapper());
        for (int i = 0; i < 5; i++) {
            writer.append(new Envelope(UUID.randomUUID(), "order-silo.order-confirmed",
                    Map.of("content-type", "test/fake"), "payload".getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void testRelayBeanUsesTheBatchSizeTheApplicationProvides() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("outboxRelaySettings", new OutboxRelaySettings(Duration.ofSeconds(1), 2));

        var relay = new AsyncMessagingConfiguration().outboxRelay(
                jdbcTemplate, transport, new ObjectMapper(), beans.getBeanProvider(OutboxRelaySettings.class),
                beans.getBeanProvider(Tracer.class), beans.getBeanProvider(Propagator.class));

        assertThat(relay.pollOnce()).as("5 waiting, batch of 2: there is more").isTrue();
        assertThat(sent).hasSize(2);
    }

    @Test
    void testRelayBeanFallsBackToTheDefaultWhenTheApplicationProvidesNone() {
        var beans = new DefaultListableBeanFactory();

        var relay = new AsyncMessagingConfiguration().outboxRelay(
                jdbcTemplate, transport, new ObjectMapper(), beans.getBeanProvider(OutboxRelaySettings.class),
                beans.getBeanProvider(Tracer.class), beans.getBeanProvider(Propagator.class));

        assertThat(relay.pollOnce()).as("5 waiting, default batch of 500: all of them, nothing more").isFalse();
        assertThat(sent).hasSize(5);
    }

    @Test
    void testRelayBeanPublishesInsideASpanWhenTheApplicationCanTrace() {
        var tracer = new SimpleTracer();
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("tracer", tracer);
        beans.registerSingleton("propagator", new HeaderReadingPropagator(tracer));

        var relay = new AsyncMessagingConfiguration().outboxRelay(
                jdbcTemplate, transport, new ObjectMapper(), beans.getBeanProvider(OutboxRelaySettings.class),
                beans.getBeanProvider(Tracer.class), beans.getBeanProvider(Propagator.class));
        relay.pollOnce();

        assertThat(sent).hasSize(5);
        assertThat(tracer.getSpans()).as("one publish span per message").hasSize(5);
        assertThat(tracer.getSpans().getFirst().getName()).isEqualTo("order-silo.order-confirmed publish");
    }

    @Test
    void testRelayBeanPublishesPlainlyWhenTheApplicationCannotTrace() {
        var beans = new DefaultListableBeanFactory();

        var relay = new AsyncMessagingConfiguration().outboxRelay(
                jdbcTemplate, transport, new ObjectMapper(), beans.getBeanProvider(OutboxRelaySettings.class),
                beans.getBeanProvider(Tracer.class), beans.getBeanProvider(Propagator.class));
        relay.pollOnce();

        assertThat(sent).as("no tracer, no decorator, and the messages still go out").hasSize(5);
    }

    private static String shippedDdl() {
        try (var ddl = OutboxRelayBeanTest.class
                .getResourceAsStream("/io/github/siloverse/messaging/outbox-postgres.sql")) {
            return new String(ddl.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
