package io.github.siloverse.messaging.rabbitmq.listener;

import com.rabbitmq.client.Connection;
import io.github.siloverse.messaging.core.api.Event;
import io.github.siloverse.messaging.core.consumer.Consumer;
import io.github.siloverse.messaging.core.consumer.ConsumerDefinition;
import io.github.siloverse.messaging.core.consumer.ConsumerRegistry;
import io.github.siloverse.messaging.core.consumer.Inbox;
import io.github.siloverse.messaging.core.consumer.MessageLoggingContext;
import io.github.siloverse.messaging.core.dispatch.DefaultMessageDispatcher;
import io.github.siloverse.messaging.core.error.MessagingConfigurationException;
import io.github.siloverse.messaging.core.naming.MessageNameRegistry;
import io.github.siloverse.messaging.core.transport.Envelope;
import io.github.siloverse.messaging.core.transport.PayloadDeserializer;
import io.github.siloverse.messaging.rabbitmq.connection.RabbitMqConnectionSettings;
import io.github.siloverse.messaging.rabbitmq.connection.RabbitMqConnector;
import io.github.siloverse.messaging.rabbitmq.consumer.RabbitPolicy;
import io.github.siloverse.messaging.rabbitmq.retry.RetryPolicy;
import io.github.siloverse.messaging.rabbitmq.retry.RetrySettings;
import io.github.siloverse.messaging.rabbitmq.retry.RetryingFailedDeliveryHandler;
import io.github.siloverse.messaging.rabbitmq.topology.RabbitMqTopologyDeclarer;
import io.github.siloverse.messaging.rabbitmq.transport.RabbitMqMessageTransport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;

/**
 * The consuming side's executable spec: dispatch typed events to @Consumer methods, ack on success, one immediate retry
 * on first failure, bounded delayed retries through the {@code .retry} queue after that, park in the DLQ when attempts
 * are exhausted.
 */
class RabbitMqMessageListenerTest {

    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1-management-alpine");

    static Connection publishConnection;
    static Connection consumeConnection;

    @BeforeAll
    static void startBrokerAndConnect() {
        rabbit.start();
        var settings = new RabbitMqConnectionSettings(
                rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), "/");
        publishConnection = RabbitMqConnector.connect(settings);
        consumeConnection = RabbitMqConnector.connect(settings);
    }

    @AfterAll
    static void closeConnections() throws Exception {
        consumeConnection.close();
        publishConnection.close();
    }

    @Test
    void deliversTypedEventToTheConsumerAndAcks() throws Exception {
        var worker = new RecordingWorker();
        var serviceName = "billing-silo";
        var consumers = registryFor("order-recorder", OrderConfirmed.class, worker, "onOrderConfirmed");
        new RabbitMqTopologyDeclarer(publishConnection).declareConsumerTopology(
                serviceName, consumers, names(), RetrySettings.DEFAULT
        );
        var listener = new RabbitMqMessageListener(
                consumeConnection, serviceName, consumers, names(), new IntPayloadDeserializer(),
                new DefaultMessageDispatcher(), new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName));
        listener.start();
        try {
            new RabbitMqMessageTransport(publishConnection).send(envelope("order-silo.order-confirmed", "42"));

            var received = worker.received.poll(10, TimeUnit.SECONDS);
            assertThat(received)
                    .as("the @Consumer method must receive the DESERIALIZED, TYPED event")
                    .isEqualTo(new OrderConfirmed(42));

            Thread.sleep(200); // let the ack land
            try (var check = publishConnection.createChannel()) {
                assertThat(check.basicGet("billing-silo-order-recorder", true))
                        .as("success must ACK: the message is consumed, not just observed")
                        .isNull();
            }
        } finally {
            listener.stop();
        }
    }

    @Test
    void firstFailureGetsOneImmediateRetry() throws Exception {
        var serviceName = "billing-silo";
        var worker = new FlakyWorker();
        var consumers = registryFor("order-flaky", PaymentRecorded.class, worker, "onPaymentRecorded");
        new RabbitMqTopologyDeclarer(publishConnection).declareConsumerTopology(serviceName, consumers, names(),
                RetrySettings.DEFAULT);

        var listener = new RabbitMqMessageListener(
                consumeConnection, serviceName, consumers, names(), new IntPayloadDeserializer(),
                new DefaultMessageDispatcher(), new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName));
        listener.start();
        try {
            new RabbitMqMessageTransport(publishConnection).send(envelope("order-silo.payment-recorded", "7"));

            var received = worker.received.poll(10, TimeUnit.SECONDS);
            assertThat(received)
                    .as("a transient failure must be retried once and then succeed")
                    .isEqualTo(new PaymentRecorded(7));
            assertThat(worker.attempts.get())
                    .as("exactly two invocations: the failure and the successful redelivery")
                    .isEqualTo(2);
        } finally {
            listener.stop();
        }
    }

    @Test
    void logFieldsOfTheMessageCoverTheConsumerAndTheFailureHandlingAndAreGoneForTheNextMessage() throws Exception {
        var serviceName = "tracing-silo";
        var worker = new LogFieldsWorker();
        var consumers = registryFor("order-log-fields", EntryRecorded.class, worker, "onEntryRecorded");
        new RabbitMqTopologyDeclarer(publishConnection).declareConsumerTopology(serviceName, consumers, names(),
                RetrySettings.DEFAULT);
        var parking = new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName);
        var fieldsWhileHandlingTheFailure = new LinkedBlockingQueue<Map<String, String>>();

        var listener = new RabbitMqMessageListener(
                consumeConnection, serviceName, consumers, names(), new IntPayloadDeserializer(),
                new DefaultMessageDispatcher(),
                (channel, delivery, definition, cause) -> {
                    fieldsWhileHandlingTheFailure.add(MDC.getCopyOfContextMap());
                    parking.handle(channel, delivery, definition, cause);
                });
        listener.start();
        try {
            var poison = new Envelope(UUID.randomUUID(), "order-silo.entry-recorded",
                    Map.of("content-type", "text/plain",
                            "traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"),
                    "13".getBytes(StandardCharsets.UTF_8));
            new RabbitMqMessageTransport(publishConnection).send(poison);
            awaitParked("tracing-silo-order-log-fields.dlq", Duration.ofSeconds(11));

            var expected = Map.of(
                    MessageLoggingContext.CONSUMER, "order-log-fields",
                    MessageLoggingContext.MESSAGE_ID, poison.messageId().toString(),
                    MessageLoggingContext.TRACE_ID, "0af7651916cd43dd8448eb211c80319c");
            assertThat(worker.fieldsWhileConsuming.poll(1, TimeUnit.SECONDS))
                    .as("the consumer's own log lines carry the message's fields")
                    .containsAllEntriesOf(expected);
            assertThat(fieldsWhileHandlingTheFailure.poll(1, TimeUnit.SECONDS))
                    .as("so do the lines written while the failure is handled, after the consumer threw")
                    .containsAllEntriesOf(expected);

            worker.fieldsWhileConsuming.clear();
            var healthy = envelope("order-silo.entry-recorded", "7");
            new RabbitMqMessageTransport(publishConnection).send(healthy);

            var next = worker.fieldsWhileConsuming.poll(5, TimeUnit.SECONDS);
            assertThat(next).as("the next message was consumed").isNotNull();
            assertThat(next).containsEntry(MessageLoggingContext.MESSAGE_ID, healthy.messageId().toString());
            assertThat(next)
                    .as("it has no traceparent, and must not inherit the trace of the message before it")
                    .doesNotContainKey(MessageLoggingContext.TRACE_ID);
        } finally {
            listener.stop();
        }
    }

    @Test
    void poisonMessageParksInTheDlqAfterAttemptsAreExhausted() throws Exception {
        var serviceName = "billing-silo";
        var worker = new PoisonWorker();
        var consumers = registryFor("order-poison", EntryRecorded.class, worker, "onEntryRecorded");
        new RabbitMqTopologyDeclarer(publishConnection).declareConsumerTopology(serviceName, consumers, names(),
                RetrySettings.DEFAULT);

        var listener = new RabbitMqMessageListener(
                consumeConnection, serviceName, consumers, names(), new IntPayloadDeserializer(),
                new DefaultMessageDispatcher(), new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName));
        listener.start();
        try {
            new RabbitMqMessageTransport(publishConnection).send(envelope("order-silo.entry-recorded", "13"));

            var parked = awaitParked("billing-silo-order-poison.dlq", Duration.ofSeconds(11));
            assertThat(parked.getProps().getHeaders())
                    .as("the broker's dead-letter audit trail must ride along")
                    .containsKey("x-death");
            assertThat(parked.getProps().getHeaders())
                    .as("the handler records WHY the message was parked, for the human who finds it")
                    .containsKey("x-parking-cause");
            // maxAttempts counts broker deliveries (x-death); each costs one extra in-process
            // invocation via the immediate requeue retry, so 2 attempts = 4 invocations
            assertThat(worker.attempts.get())
                    .as("a deterministic failure costs a bounded number of invocations -- never a loop")
                    .isEqualTo(4);
        } finally {
            listener.stop();
        }
    }

    @Test
    void dedupConsumerProcessesADuplicateDeliveryExactlyOnce() throws Exception {
        var serviceName = "billing-silo";
        var worker = new RecordingDedupWorker();
        var consumers = registryFor("order-dedup", OrderConfirmed.class, worker, "onOrderConfirmed", true);
        new RabbitMqTopologyDeclarer(publishConnection).declareConsumerTopology(
                serviceName, consumers, names(), RetrySettings.DEFAULT
        );

        var listener = new RabbitMqMessageListener(consumeConnection, serviceName, consumers, names(),
                new IntPayloadDeserializer(), new DefaultMessageDispatcher(), new InMemoryInbox()
                , new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName));
        listener.start();
        try {
            // same messageId twice = the wire-level duplicate the relay's crash story promises
            var duplicateId = UUID.randomUUID();
            var transport = new RabbitMqMessageTransport(publishConnection);
            transport.send(new Envelope(duplicateId, "order-silo.order-confirmed",
                    Map.of("content-type", "text/plain"), "42".getBytes(StandardCharsets.UTF_8)));
            transport.send(new Envelope(duplicateId, "order-silo.order-confirmed",
                    Map.of("content-type", "text/plain"), "42".getBytes(StandardCharsets.UTF_8)));

            assertThat(worker.received.poll(10, TimeUnit.SECONDS))
                    .as("the first delivery is processed")
                    .isEqualTo(new OrderConfirmed(42));
            assertThat(worker.received.poll(2, TimeUnit.SECONDS))
                    .as("the duplicate is acked away WITHOUT reaching business logic")
                    .isNull();
        } finally {
            listener.stop();
        }
    }

    @Test
    void dedupConsumerWithoutAnInboxFailsStartNamingTheConsumer() {
        var serviceName = "billing-silo";
        var worker = new RecordingDedupWorker();
        var consumers = registryFor("order-dedup-unwired", OrderConfirmed.class, worker, "onOrderConfirmed", true);
        var listener = new RabbitMqMessageListener(consumeConnection, serviceName, consumers, names(),
                new IntPayloadDeserializer(), new DefaultMessageDispatcher(),
                new RetryingFailedDeliveryHandler(RetrySettings.DEFAULT, serviceName));

        assertThatThrownBy(listener::start)
                .as("dedup = true is a promise the listener cannot keep without an Inbox --"
                        + " refuse loudly at startup, not silently at first duplicate")
                .isInstanceOf(MessagingConfigurationException.class)
                .hasMessageContaining("order-dedup-unwired")
                .hasMessageContaining("Inbox");
    }

    // -- fixtures ------------------------------------------------------------

    public record OrderConfirmed(int orderId) implements Event {
    }

    public record PaymentRecorded(int paymentId) implements Event {
    }

    public record EntryRecorded(int entryId) implements Event {
    }

    static final class RecordingWorker {
        final BlockingQueue<OrderConfirmed> received = new LinkedBlockingQueue<>();

        @Consumer(id = "order-recorder")
        void onOrderConfirmed(OrderConfirmed event) {
            received.add(event);
        }
    }

    static final class RecordingDedupWorker {
        final BlockingQueue<OrderConfirmed> received = new LinkedBlockingQueue<>();

        @Consumer(id = "order-dedup", dedup = true)
        void onOrderConfirmed(OrderConfirmed event) {
            received.add(event);
        }
    }

    /** In-memory stand-in for the JDBC inbox: enough to prove the listener honors the flag. */
    static final class InMemoryInbox implements Inbox {
        private final Set<String> processed = ConcurrentHashMap.newKeySet();

        @Override
        public boolean processOnce(String consumerId, UUID messageId, Runnable invocation) {
            if (!processed.add(consumerId + ":" + messageId)) {
                return false;
            }
            invocation.run();
            return true;
        }
    }

    static final class LogFieldsWorker {
        final BlockingQueue<Map<String, String>> fieldsWhileConsuming = new LinkedBlockingQueue<>();

        @Consumer(id = "order-log-fields")
        @RabbitPolicy(maxAttempts = 1, delayMillis = 500)
        void onEntryRecorded(EntryRecorded event) {
            var fields = MDC.getCopyOfContextMap();
            fieldsWhileConsuming.add(fields == null ? Map.of() : fields);
            if (event.entryId() == 13) {
                throw new IllegalStateException("deterministic failure, poison message");
            }
        }
    }

    static final class FlakyWorker {
        final AtomicInteger attempts = new AtomicInteger();
        final BlockingQueue<PaymentRecorded> received = new LinkedBlockingQueue<>();

        @Consumer(id = "order-flaky")
        void onPaymentRecorded(PaymentRecorded event) {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("transient failure, works on retry");
            }
            received.add(event);
        }
    }

    static final class PoisonWorker {
        final AtomicInteger attempts = new AtomicInteger();

        @Consumer(id = "order-poison")
        @RabbitPolicy(maxAttempts = 2, delayMillis = 500)
        void onEntryRecorded(EntryRecorded event) {
            attempts.incrementAndGet();
            throw new IllegalStateException("deterministic failure, poison message");
        }
    }

    /** Payload is the int rendered as a UTF-8 string; enough to prove typed round-trips. */
    static final class IntPayloadDeserializer implements PayloadDeserializer {
        @Override
        public <T> T deserialize(byte[] payload, Class<T> type) {
            int value = Integer.parseInt(new String(payload, StandardCharsets.UTF_8));
            Object event;
            if (type == OrderConfirmed.class) {
                event = new OrderConfirmed(value);
            } else if (type == PaymentRecorded.class) {
                event = new PaymentRecorded(value);
            } else if (type == EntryRecorded.class) {
                event = new EntryRecorded(value);
            } else {
                throw new AssertionError("unexpected type " + type);
            }
            return type.cast(event);
        }
    }

    private static MessageNameRegistry names() {
        return MessageNameRegistry.builder()
                .register(OrderConfirmed.class, "order-silo.order-confirmed")
                .register(PaymentRecorded.class, "order-silo.payment-recorded")
                .register(EntryRecorded.class, "order-silo.entry-recorded")
                .freeze();
    }

    private static ConsumerRegistry registryFor(String id, Class<?> messageClass, Object worker, String methodName) {
        return registryFor(id, messageClass, worker, methodName, false);
    }

    private static ConsumerRegistry registryFor(
            String id, Class<?> messageClass, Object worker, String methodName, boolean dedup) {
        try {
            var registry = new ConsumerRegistry();
            var method = worker.getClass().getDeclaredMethod(methodName, messageClass);
            method.setAccessible(true); // registration's contract: the scanner does this at scan time
            registry.register(new ConsumerDefinition(id, messageClass, worker, method, -1, dedup));
            registry.freeze();
            return registry;
        } catch (NoSuchMethodException e) {
            throw new AssertionError("fixture consumer method is missing", e);
        }
    }

    private static Envelope envelope(String messageType, String payload) {
        return new Envelope(
                UUID.randomUUID(),
                messageType,
                Map.of("content-type", "text/plain"),
                payload.getBytes(StandardCharsets.UTF_8));
    }

    private static com.rabbitmq.client.GetResponse awaitParked(String queue, Duration deadline) throws Exception {
        var end = Instant.now().plus(deadline);
        while (Instant.now().isBefore(end)) {
            try (var channel = publishConnection.createChannel()) {
                var response = channel.basicGet(queue, true);
                if (response != null) {
                    return response;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no message parked in '" + queue + "' within " + deadline);
    }
}
