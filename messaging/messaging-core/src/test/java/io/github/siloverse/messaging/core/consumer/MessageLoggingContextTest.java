package io.github.siloverse.messaging.core.consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MessageLoggingContextTest {

    static final String TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    final MessageLoggingContext loggingContext = new MessageLoggingContext();

    @BeforeEach
    @AfterEach
    void cleanThread() {
        MDC.clear();
    }

    @Test
    void testWhileOpenTheThreadCarriesConsumerMessageIdAndTraceId() {
        var context = new MessageContext("order-recorder", "m-1", Map.of("traceparent", TRACEPARENT));

        try (var ignored = loggingContext.open(context)) {
            assertThat(MDC.get(MessageLoggingContext.CONSUMER)).isEqualTo("order-recorder");
            assertThat(MDC.get(MessageLoggingContext.MESSAGE_ID)).isEqualTo("m-1");
            assertThat(MDC.get(MessageLoggingContext.TRACE_ID)).isEqualTo("0af7651916cd43dd8448eb211c80319c");
        }
    }

    @Test
    void testAfterCloseTheFieldsAreGone() {
        var context = new MessageContext("order-recorder", "m-1", Map.of("traceparent", TRACEPARENT));

        loggingContext.open(context).close();

        assertThat(MDC.get(MessageLoggingContext.CONSUMER)).isNull();
        assertThat(MDC.get(MessageLoggingContext.MESSAGE_ID)).isNull();
        assertThat(MDC.get(MessageLoggingContext.TRACE_ID)).isNull();
    }

    @Test
    void testAMessageWithoutIdOrTraceAddsOnlyTheConsumer() {
        var context = new MessageContext("order-recorder", null, Map.of());

        try (var ignored = loggingContext.open(context)) {
            assertThat(MDC.get(MessageLoggingContext.CONSUMER)).isEqualTo("order-recorder");
            assertThat(MDC.get(MessageLoggingContext.MESSAGE_ID)).isNull();
            assertThat(MDC.get(MessageLoggingContext.TRACE_ID)).isNull();
        }
    }

    @Test
    void testStaleValuesOfAnEarlierMessageAreNotCarriedIntoTheNext() {
        MDC.put(MessageLoggingContext.MESSAGE_ID, "left-over");
        MDC.put(MessageLoggingContext.TRACE_ID, "left-over-trace");
        var context = new MessageContext("order-recorder", null, Map.of());

        try (var ignored = loggingContext.open(context)) {
            assertThat(MDC.get(MessageLoggingContext.MESSAGE_ID)).isNull();
            assertThat(MDC.get(MessageLoggingContext.TRACE_ID)).isNull();
        }
    }

    @Test
    void testWhatWasOnTheThreadBeforeIsRestoredOnClose() {
        MDC.put("application.field", "kept");
        var context = new MessageContext("order-recorder", "m-1", Map.of());

        try (var ignored = loggingContext.open(context)) {
            assertThat(MDC.get("application.field")).as("still visible while a message is handled").isEqualTo("kept");
        }

        assertThat(MDC.getCopyOfContextMap()).containsExactly(Map.entry("application.field", "kept"));
    }

    @Test
    void testWhatAConsumerPutsOnTheThreadDoesNotOutliveItsMessage() {
        var context = new MessageContext("order-recorder", "m-1", Map.of());

        try (var ignored = loggingContext.open(context)) {
            MDC.put("consumer.own_field", "from the consumer");
        }

        assertThat(MDC.get("consumer.own_field")).isNull();
    }

    @Test
    void testAClosedScopeLeavesAnEmptyThreadEmpty() {
        loggingContext.open(new MessageContext("order-recorder", "m-1", Map.of())).close();

        var after = MDC.getCopyOfContextMap();
        assertThat(after == null || after.isEmpty()).isTrue();
    }
}
