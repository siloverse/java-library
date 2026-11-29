package io.github.siloverse.messaging.core.consumer;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MessageContextTest {

    static final String TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    @Test
    void testTraceIdIsTheSecondPartOfTheTraceparentHeader() {
        var context = new MessageContext("order-recorder", "m-1", Map.of("traceparent", TRACEPARENT));

        assertThat(context.traceId()).contains("0af7651916cd43dd8448eb211c80319c");
    }

    @Test
    void testAMessageWithoutTraceparentHasNoTraceId() {
        var context = new MessageContext("order-recorder", "m-1", Map.of("content-type", "text/plain"));

        assertThat(context.traceId()).isEmpty();
    }

    @Test
    void testAMalformedTraceparentHasNoTraceId() {
        assertThat(new MessageContext("c", "m", Map.of("traceparent", "not-a-traceparent")).traceId()).isEmpty();
        assertThat(new MessageContext("c", "m", Map.of("traceparent", "")).traceId()).isEmpty();
        assertThat(new MessageContext("c", "m", Map.of("traceparent", "00-abc-def-01-extra")).traceId()).isEmpty();
    }

    @Test
    void testHeaderIsLookedUpByNameAndAbsentIsEmpty() {
        var context = new MessageContext("order-recorder", "m-1", Map.of("content-type", "text/plain"));

        assertThat(context.header("content-type")).contains("text/plain");
        assertThat(context.header("missing")).isEmpty();
    }

    @Test
    void testAMessageWithoutHeadersHasAnEmptyHeaderMap() {
        var context = new MessageContext("order-recorder", "m-1", null);

        assertThat(context.headers()).isEmpty();
        assertThat(context.traceId()).isEmpty();
    }

    @Test
    void testHeadersAreCopiedSoLaterChangesToTheSourceDoNotLeakIn() {
        var source = new HashMap<String, String>();
        source.put("content-type", "text/plain");
        var context = new MessageContext("order-recorder", "m-1", source);

        source.put("traceparent", TRACEPARENT);

        assertThat(context.traceId()).isEmpty();
        assertThatThrownBy(() -> context.headers().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void testTheConsumerIsRequiredTheMessageIdIsNot() {
        assertThatThrownBy(() -> new MessageContext(null, "m-1", Map.of()))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("consumerId");
        assertThat(new MessageContext("order-recorder", null, Map.of()).messageId()).isNull();
    }
}
