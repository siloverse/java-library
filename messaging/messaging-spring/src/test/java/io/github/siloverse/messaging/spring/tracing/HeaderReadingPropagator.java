package io.github.siloverse.messaging.spring.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import java.util.List;

/**
 * A propagator for tests: it starts the span on the given tracer and notes which
 * {@code traceparent} it was handed, so a test can see that the message's own headers
 * were used as the parent.
 */
public class HeaderReadingPropagator implements Propagator {

    public static final String PARENT_TAG = "test.parent";

    private final Tracer tracer;

    public HeaderReadingPropagator(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    public List<String> fields() {
        return List.of("traceparent");
    }

    @Override
    public <C> void inject(TraceContext context, C carrier, Setter<C> setter) {
    }

    @Override
    public <C> Span.Builder extract(C carrier, Getter<C> getter) {
        String parent = getter.get(carrier, "traceparent");
        return tracer.spanBuilder().tag(PARENT_TAG, parent == null ? "none" : parent);
    }
}
