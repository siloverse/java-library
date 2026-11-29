package io.github.siloverse.messaging.core.consumer;

import org.slf4j.MDC;

import java.util.Map;

public class MessageLoggingContext {

    public static final String MESSAGE_ID = "messaging.message_id";
    public static final String CONSUMER = "messaging.consumer";
    public static final String TRACE_ID = "messaging.trace_id";

    public Scope open(MessageContext context) {
        Map<String, String> previous = MDC.getCopyOfContextMap();

        MDC.put(CONSUMER, context.consumerId());
        MDC.remove(MESSAGE_ID);
        MDC.remove(TRACE_ID);

        if (context.messageId() != null) {
            MDC.put(MESSAGE_ID, context.messageId());
        }

        context.traceId().ifPresent(traceId -> MDC.put(TRACE_ID, traceId));

        return () -> {
            if (previous == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previous);
            }
        };
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {

        @Override
        void close();
    }
}