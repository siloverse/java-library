package io.github.siloverse.messaging.spring.tracing;

import io.github.siloverse.messaging.core.transport.Envelope;
import io.github.siloverse.messaging.core.transport.MessageTransport;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import java.util.Map;
import java.util.Objects;

public class TracingMessageTransport implements MessageTransport {

    private final MessageTransport messageTransport;
    private final Tracer tracer;
    private final Propagator propagator;

    public TracingMessageTransport(MessageTransport messageTransport, Tracer tracer, Propagator propagator) {
        this.messageTransport = Objects.requireNonNull(messageTransport, "messageTransport must not be null");
        this.tracer = Objects.requireNonNull(tracer, "tracer must not be null");
        this.propagator = Objects.requireNonNull(propagator, "propagator must not be null");
    }

    @Override
    public void send(Envelope envelope) {
        Span span = propagator.extract(envelope.headers(), Map::get)
                .name(envelope.messageType() + " publish")
                .start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            span.tag("messaging.message.id", envelope.messageId().toString());
            messageTransport.send(envelope);
        } catch (RuntimeException failure) {
            span.error(failure);
            throw failure;
        } finally {
            span.end();
        }
    }
}