# siloverse messaging

Event/command messaging for silo services: transactional publishing (outbox + relay),
RabbitMQ transport with publisher confirms, typed consumption with a bounded failure
policy, and opt-in deduplication.

**The delivery contract, in one line:** at-least-once delivery, exactly-once *committed
effects* for consumers that opt into `dedup = true` — everything outside the consumer's
transaction is your responsibility.

## Modules

| module | depends on | contents |
|---|---|---|
| `messaging-core` | slf4j-api | markers (`Event`, `Command`), bus interfaces, `MessageNameRegistry`, `ConsumerRegistry`, ports (`MessageTransport`, `PayloadSerializer`, `PayloadDeserializer`, `OutboxWriter`, `Inbox`) |
| `messaging-spring` | core, Spring (no Boot), Jackson | consumer scanning, `MessagingConfiguration` + `AsyncMessagingConfiguration`, outbox writer + relay, `JdbcInbox`, Jackson serializers, lifecycle |
| `messaging-rabbitmq` | core, amqp-client | `RabbitMqConnector`, `RabbitMqMessageTransport` (publisher confirms), `RabbitMqTopologyDeclarer`, `RabbitMqMessageListener` |
| `messaging-flyway` | spring, Flyway | optional: `MessagingSchemaMigration` creates and upgrades the library's tables in your database |

The library uses Spring Framework directly and works fine inside a Spring Boot service —
Boot's auto-configured `DataSource`, `JdbcTemplate`, `TransactionTemplate` and
`ObjectMapper` are exactly the beans it consumes.

## 1. Dependencies

```kotlin
implementation("io.github.siloverse:messaging-spring:<version>")
implementation("io.github.siloverse:messaging-rabbitmq:<version>")
// messaging-core arrives transitively via api(...)

// optional: let the library create and upgrade its own tables (section 3)
implementation("io.github.siloverse:messaging-flyway:<version>")
```

## 2. The contract jar: message classes + wire names travel together

Each silo ships its messages in a separate `messages` module that both the publisher and
every consumer depend on. Wire names are registered there — never derived from class names
(a rename must never change what is on the wire):

```java
// order-silo-messages jar
public record OrderConfirmed(UUID orderId, int amount) implements Event {}

public final class OrderSiloMessages {
    public static MessageNameRegistry names() {
        return MessageNameRegistry.builder()
                .register(OrderConfirmed.class, "order-silo.order-confirmed")
                .freeze();
    }
}
```

Convention: `<service>.<message>`, lowercase-dashed.

## 3. Database schema

The library needs two tables in **your** database, because their rows commit together with
your business data: `messaging_outbox` and `messaging_inbox`. Their definitions are numbered
scripts inside the `messaging-spring` jar:

```
io/github/siloverse/messaging/db/postgres/
    V1__messaging_outbox.sql
    V2__messaging_inbox.sql
    V3__messaging_outbox_unpublished_index.sql
```

Every script is written with `IF NOT EXISTS`, so it is safe on a database that already has
the tables from an earlier version. A later library version adds a `V4`, never changes an
old script.

There are two ways to apply them. Choose one.

**Let the library do it (recommended).** Add `messaging-flyway` and declare one bean per
`DataSource` that holds an outbox:

```java
@Bean(initMethod = "migrate")
MessagingSchemaMigration messagingSchema(DataSource dataSource) {
    return new MessagingSchemaMigration(dataSource);          // or (dataSource, "my_schema")
}
```

It runs the scripts with Flyway at startup, before the relay starts, and records them in
its own table, `messaging_schema_history`. Your own migrations and their
`flyway_schema_history` are not touched, and your version numbers and the library's never
meet. Upgrading the library upgrades its tables.

If your own migrations also create `messaging_outbox` (from before this module existed),
let them run first, for example with `@DependsOn` on your Flyway bean: a plain
`CREATE TABLE` fails when the table is already there, the library's scripts do not.

**Do it yourself.** Copy the scripts into your own migration tool and do not add the
module. Use this when every database change must be reviewed, or when the application's
database user may not create tables. You then have to copy each new script when you
upgrade the library; the release notes name them.

`V3` is a partial index on the rows not yet published. The relay and the backlog gauges ask
for exactly those rows, so it stays as small as the backlog however large the table grows.

### Retention

A published outbox row has done its job; so has an inbox row once no duplicate of its
message can arrive any more. The library deletes both, on the relay's thread:

| | default |
|---|---|
| published outbox rows | 7 days after they were published |
| inbox rows | 30 days after they were written |
| how | batches of 1,000, once an hour (first run within 30 s of startup) |

An unpublished outbox row is never deleted, whatever its age. To change the values, or to
switch the cleanup off, provide a bean:

```java
@Bean
MessagingRetentionSettings retention() {
    return MessagingRetentionSettings.keepForever();
    // or: new MessagingRetentionSettings(Duration.ofDays(2), Duration.ofDays(14), 1_000, Duration.ofHours(1))
}
```

Keep the inbox longer than any duplicate can still arrive: a duplicate that comes after its
inbox row is gone is processed again. The outbox is a delivery queue, not a record of what
happened; keep your own record if you need one.

## 4. Wiring (one `@Configuration` in your Boot service)

Register both library configurations and provide the app side of the contract:

```java
@Configuration
@Import({MessagingConfiguration.class, AsyncMessagingConfiguration.class})
class MessagingWiring {

    // -- broker connection: config in, library handles the rest --------------

    @Bean
    RabbitMqConnectionSettings rabbitSettings(
            @Value("${rabbit.host}") String host, @Value("${rabbit.port}") int port,
            @Value("${rabbit.username}") String user, @Value("${rabbit.password}") String password) {
        return new RabbitMqConnectionSettings(host, port, user, password);
    }

    @Bean(destroyMethod = "close")
    Connection rabbitConnection(RabbitMqConnectionSettings settings) {
        return RabbitMqConnector.connect(settings);   // auto-recovering, library policy
    }

    @Bean
    MessageTransport messageTransport(Connection connection) {
        return new RabbitMqMessageTransport(connection);   // publisher confirms: return = durably accepted
    }

    // -- serialization + names ----------------------------------------------

    @Bean
    PayloadSerializer payloadSerializer(ObjectMapper mapper) {
        return new JacksonPayloadSerializer(mapper);
    }

    @Bean
    MessageNameRegistry messageNames() {
        // your own names + every silo you consume from, merged with cross-jar checks
        return MessageNameRegistry.compose(
                BillingSiloMessages.names(),
                OrderSiloMessages.names());
    }

    // -- topology: declared at startup, after the consumer registry freezes --

    @Bean
    TopologyDeclaration rabbitTopology(Connection connection, ConsumerRegistry consumers,
            MessageNameRegistry names) {
        var declarer = new RabbitMqTopologyDeclarer(connection);
        return () -> {
            declarer.declarePublisherTopology(names);
            declarer.declareConsumerTopology("billing-silo", consumers, names);
        };
    }

    // -- consuming: own connection, owned by the assembly --------------------

    @Bean
    MessageListener rabbitListener(RabbitMqConnectionSettings settings, ConsumerRegistry consumers,
            MessageNameRegistry names, ObjectMapper mapper, MessageDispatcher dispatcher,
            JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        return new MessageListener() {
            private Connection consumeConnection;
            private RabbitMqMessageListener listener;

            @Override public void start() {
                // separate connection: broker flow control throttles publishers and
                // must not starve consumers
                consumeConnection = RabbitMqConnector.connect(settings);
                listener = new RabbitMqMessageListener(consumeConnection, "billing-silo",
                        consumers, names, new JacksonPayloadDeserializer(mapper), dispatcher,
                        new JdbcInbox(jdbcTemplate, transactionTemplate));  // omit if no dedup consumers
                listener.start();
            }

            @Override public void stop() {
                if (listener != null) listener.stop();
                try { if (consumeConnection != null) consumeConnection.close(); } catch (Exception ignored) {}
            }
        };
    }
}
```

Startup and shutdown ordering (scan → freeze → declare topology → start listeners →
start relay; reverse on shutdown) is handled by the library's `MessagingLifecycle`.
Optional: an `OutboxRelaySettings` bean to change the relay's poll interval (default 1 s) and
its batch size (default 500). One poll loads at most one batch into memory; when a batch
was full the relay polls again at once, so a backlog drains without waiting for the next
interval and the order of messages never changes.

## 5. Publishing

Pick the bus by asking: **does this message assert a database-committed fact?**

```java
@Service
class OrderService {
    private final TransactionAwareAsynchronousBus bus;   // inject by the SPECIFIC type

    @Transactional
    void confirmOrder(UUID orderId) {
        // ... business writes ...
        bus.publish(new OrderConfirmed(orderId, 42));
        // outbox row commits WITH the business writes; rollback -> nothing is sent.
        // Committed => delivered at least once (duplicates possible).
    }
}
```

- `TransactionAwareAsynchronousBus` — for messages asserting committed facts (the default
  choice). Requires a transaction to join.
- `AsynchronousBus` — direct to broker, at-most-once on crash. Only for stateless
  publishers and self-healing messages (heartbeats, cache hints). Never publish a
  committed-fact message with it, and never call it inside a transaction you might roll
  back (the ghost-message trap).
- `SynchronousBus` — same-thread, same-transaction, in-process participants.

## 6. Consuming

```java
@Component
class OrderWorker {

    @Consumer(id = "order-worker")                    // id is REQUIRED: queue name + inbox key
    void on(OrderConfirmed event) {
        // at-least-once: this method MUST be idempotent.
        // Ask: would running twice with the same message change the outcome twice?
    }

    @Consumer(id = "invoice-biller", dedup = true)    // handler that cannot be idempotent
    @Transactional                                    // optional: REQUIRED joins the inbox tx
    void bill(OrderConfirmed event) {
        // exactly-once COMMITTED effects: everything synchronous, on this thread,
        // against this service's DataSource commits atomically with the dedup ledger --
        // including TransactionAwareAsynchronousBus publishes (exactly-once chaining).
        // OUTSIDE the guarantee: other threads, other DataSources, REQUIRES_NEW,
        // emails/HTTP/files.
    }
}
```

Failure policy (fixed, per delivery): first failure → one immediate retry; second →
the message parks in `<service>-<consumer-id>.dlq` with an ERROR log naming the message
id and cause. The DLQ pages a human: fix the cause, then replay. Never a loss, never a
loop.

## 7. Observability

Everything here is optional: an application without a metrics or tracing stack starts and
works exactly as before.

**Outbox backlog (metrics).** With Micrometer on the classpath the library offers a
`MeterBinder`; Spring Boot binds it to the application's registry. Two gauges:

| Metric | Meaning |
|---|---|
| `messaging.outbox.unpublished` | outbox rows not yet sent to the broker |
| `messaging.outbox.oldest.unpublished.age` (seconds) | how long the oldest of them has waited; 0 when none |

Alert on the second one: a growing age means the relay cannot reach the broker. Each gauge
runs one query per scrape and needs a database connection. Without Spring Boot the binder
is a bean nobody calls; bind it yourself with `binder.bindTo(registry)`.

**Publishing (tracing).** When the context has a `Tracer` and a `Propagator`, every send to
the broker runs in a span named `<message type> publish`. Its parent is the trace stored in
the message's headers, so the span joins the trace of the request that wrote the outbox row,
also when the relay sends it minutes later.

**Consuming (log fields).** While a delivery is handled, including the handling of a failure
after the consumer threw, these fields are in the logging context (MDC) of the listener
thread:

| Field | Value |
|---|---|
| `messaging.consumer` | the `@Consumer` id |
| `messaging.message_id` | the message id |
| `messaging.trace_id` | the trace id from the message's `traceparent` header, when there is one |

So the "retrying" and "parked in DLQ" lines can be found by trace id, although no span is
active when they are written. The fields are removed when the delivery is finished, together
with anything the consumer itself put into the logging context. They exist only on the
listener thread and only with a logging backend that supports MDC (Logback, Log4j).

To ship them with the OpenTelemetry Logback appender, tell the appender to capture them.
Name the fields: with `*` the appender also ships Spring's own `traceId` and `spanId`, which
repeat what it already sends as `trace_id` and `span_id`.

```xml
<appender name="OTEL" class="io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender">
    <captureMdcAttributes>messaging.consumer,messaging.message_id,messaging.trace_id</captureMdcAttributes>
</appender>
```

## Guarantees cheat-sheet

| you do | you get |
|---|---|
| publish via tx-aware bus, commit | delivered at least once |
| publish via tx-aware bus, rollback | nothing delivered |
| consume (default) | at-least-once invocation — be idempotent |
| consume with `dedup = true` | exactly-once committed effects in your DB tx |
| side effects outside the tx | your responsibility (idempotency keys: use the message id) |
