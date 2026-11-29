package io.github.siloverse.messaging.spring.config;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import io.github.siloverse.messaging.spring.listener.MessageListener;
import io.github.siloverse.messaging.spring.outbox.OutboxRelay;
import io.github.siloverse.messaging.spring.outbox.OutboxRelaySettings;
import io.github.siloverse.messaging.spring.retention.MessagingCleanup;
import io.github.siloverse.messaging.spring.retention.MessagingRetentionSettings;
import io.github.siloverse.messaging.spring.topology.TopologyDeclaration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Starts and stops the messaging machinery in the only order that is safe.
 *
 * <p>{@code start()} runs after the consumer registry is frozen (Spring finishes
 * {@code SmartInitializingSingleton} callbacks before starting lifecycle beans): first every
 * {@link TopologyDeclaration} declares exchanges, queues and bindings, then every {@link MessageListener} starts
 * consuming (queues must exist first), THEN the outbox relay is scheduled -- a relay tick before declaration would
 * publish into a missing exchange. {@code stop()} runs before singletons are destroyed: listeners stop first, then the
 * relay, so everything is quiet before the broker connection beans close.
 *
 * <p>The scheduler is library-owned (single thread, {@code outbox-relay-} prefix): created on
 * start, destroyed on stop -- close what you open. A failed relay tick is logged and the schedule continues: unstamped
 * rows are retried on the next tick, which IS the relay's retry mechanism.
 *
 * <p>The same thread also runs the cleanup of rows that have done their job, far less often than the relay. One
 * thread means the two never run at the same moment, and there is no second scheduler to own.
 */
public class MessagingLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(MessagingLifecycle.class);

    private final OutboxRelay relay;
    private final OutboxRelaySettings settings;
    private final List<TopologyDeclaration> topologyDeclarations;
    private final List<MessageListener> messageListeners;
    private final MessagingCleanup cleanup; // null = this application does not clean up through the library
    private final MessagingRetentionSettings retentionSettings;

    private static final Duration FIRST_CLEANUP_AT_THE_LATEST_AFTER = Duration.ofSeconds(30);

    private ThreadPoolTaskScheduler scheduler;
    private volatile boolean running;

    /** Without cleanup: the relay only. */
    public MessagingLifecycle(
            OutboxRelay relay,
            OutboxRelaySettings settings,
            List<TopologyDeclaration> topologyDeclarations,
            List<MessageListener> messageListeners
    ) {
        this(relay, settings, topologyDeclarations, messageListeners, null, MessagingRetentionSettings.DEFAULT);
    }

    public MessagingLifecycle(
            OutboxRelay relay,
            OutboxRelaySettings settings,
            List<TopologyDeclaration> topologyDeclarations,
            List<MessageListener> messageListeners,
            MessagingCleanup cleanup,
            MessagingRetentionSettings retentionSettings
    ) {
        this.relay = Objects.requireNonNull(relay, "relay must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.topologyDeclarations =
                List.copyOf(Objects.requireNonNull(topologyDeclarations, "topologyDeclarations must not be null"));
        this.messageListeners =
                List.copyOf(Objects.requireNonNull(messageListeners, "messageListeners must not be null"));
        this.cleanup = cleanup;
        this.retentionSettings = Objects.requireNonNull(retentionSettings, "retentionSettings must not be null");
    }

    @Override
    public void start() {
        if (running) {
            return;
        }

        topologyDeclarations.forEach(TopologyDeclaration::declare);
        messageListeners.forEach(MessageListener::start);

        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("outbox-relay-");
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::relayTick, settings.pollInterval());
        if (cleanup != null) {
            Duration interval = retentionSettings.interval();
            Duration firstRun = interval.compareTo(FIRST_CLEANUP_AT_THE_LATEST_AFTER) < 0
                    ? interval : FIRST_CLEANUP_AT_THE_LATEST_AFTER;
            scheduler.scheduleWithFixedDelay(this::cleanupTick, Instant.now().plus(firstRun), interval);
        }

        running = true;
        log.info("Messaging started: topology declared ({} declaration(s)), {} listener(s) consuming,"
                        + " outbox relay polling every {}",
                topologyDeclarations.size(), messageListeners.size(), settings.pollInterval());
    }

    @Override
    public void stop() {
        if (!running) {
            return;
        }
        running = false;

        messageListeners.forEach(MessageListener::stop);
        scheduler.shutdown();
        scheduler = null;
        log.info("Messaging stopped: listeners stopped, outbox relay cancelled");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void relayTick() {
        try {
            boolean more;
            do {
                more = relay.pollOnce();
            } while (running && more);
        } catch (RuntimeException e) {
            log.warn("Outbox relay tick failed; unstamped rows will be retried next tick", e);
        }
    }

    private void cleanupTick() {
        try {
            cleanup.runOnce();
        } catch (RuntimeException e) {
            log.warn("Messaging cleanup failed; rows stay and the next run tries again", e);
        }
    }
}
