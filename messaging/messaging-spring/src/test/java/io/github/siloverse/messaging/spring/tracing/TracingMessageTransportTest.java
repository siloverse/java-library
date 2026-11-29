package io.github.siloverse.messaging.spring.tracing;

import io.github.siloverse.messaging.core.error.MessagingException;
import io.github.siloverse.messaging.core.transport.Envelope;
import io.github.siloverse.messaging.core.transport.MessageTransport;
import io.micrometer.tracing.test.simple.SimpleTracer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TracingMessageTransportTest {

    static final String TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    final SimpleTracer tracer = new SimpleTracer();
    final List<Envelope> sent = new ArrayList<>();

    final Envelope envelope = new Envelope(UUID.randomUUID(), "ledger.transfer-booked",
            Map.of("traceparent", TRACEPARENT, "content-type", "application/json"),
            "{}".getBytes(StandardCharsets.UTF_8));

    private TracingMessageTransport tracing(MessageTransport transport) {
        return new TracingMessageTransport(transport, tracer, new HeaderReadingPropagator(tracer));
    }

    @Test
    void testEnvelopeReachesTheWrappedTransportUnchanged() {
        tracing(sent::add).send(envelope);

        assertThat(sent).containsExactly(envelope);
    }

    @Test
    void testOneSpanPerSendNamedAfterTheMessageTypeAndFinished() {
        tracing(sent::add).send(envelope);

        assertThat(tracer.getSpans()).hasSize(1);
        var span = tracer.getSpans().getFirst();
        assertThat(span.getName()).isEqualTo("ledger.transfer-booked publish");
        assertThat(span.getTags()).containsEntry("messaging.message.id", envelope.messageId().toString());
        assertThat(span.getEndTimestamp()).as("the span is ended").isNotNull();
        assertThat(span.getError()).isNull();
    }

    @Test
    void testSpanContinuesTheTraceStoredInTheMessageHeaders() {
        tracing(sent::add).send(envelope);

        assertThat(tracer.getSpans().getFirst().getTags())
                .as("the parent comes from the envelope, not from the calling thread")
                .containsEntry(HeaderReadingPropagator.PARENT_TAG, TRACEPARENT);
    }

    @Test
    void testFailedSendIsRecordedOnTheSpanAndStillThrown() {
        var brokerDown = new MessagingException("broker unavailable (test)");
        MessageTransport failing = e -> {
            throw brokerDown;
        };

        assertThatThrownBy(() -> tracing(failing).send(envelope)).isSameAs(brokerDown);

        var span = tracer.getSpans().getFirst();
        assertThat(span.getError()).isSameAs(brokerDown);
        assertThat(span.getEndTimestamp()).as("ended even when the send failed").isNotNull();
    }
}
