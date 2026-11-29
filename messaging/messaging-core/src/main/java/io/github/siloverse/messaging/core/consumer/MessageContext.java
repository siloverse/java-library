package io.github.siloverse.messaging.core.consumer;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public record MessageContext(
        String consumerId,
        String messageId,
        Map<String, String> headers
) {

    private static final String TRACE_PARENT = "traceparent";

    public MessageContext {
        Objects.requireNonNull(consumerId, "consumerId must not be null");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public Optional<String> header(String name) {
        return Optional.ofNullable(headers.get(name));
    }

    public Optional<String> traceId() {
        return header(TRACE_PARENT)
                .map(value -> value.split("-"))
                .filter(parts -> parts.length == 4)
                .map(parts -> parts[1]);
    }
}