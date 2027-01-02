package com.example.demo.tracing.infrastructure.micrometer;

import com.example.demo.tracing.port.TraceContextPropagator;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Micrometer Tracing / OpenTelemetry adapter implementing {@link TraceContextPropagator}.
 * Safely degrades to pass-through execution when tracing beans are absent (e.g., slice tests).
 */
@Component
public class MicrometerTraceContextPropagator implements TraceContextPropagator {

    private static final String TRACEPARENT_HEADER = "traceparent";

    private final ObjectProvider<Tracer> tracerProvider;
    private final ObjectProvider<Propagator> propagatorProvider;

    public MicrometerTraceContextPropagator(ObjectProvider<Tracer> tracerProvider,
                                            ObjectProvider<Propagator> propagatorProvider) {
        this.tracerProvider = tracerProvider;
        this.propagatorProvider = propagatorProvider;
    }

    @Override
    public Optional<String> currentTraceparent() {
        Tracer tracer = tracerProvider.getIfAvailable();
        Propagator propagator = propagatorProvider.getIfAvailable();
        if (tracer == null || propagator == null) {
            return Optional.empty();
        }
        Span current = tracer.currentSpan();
        if (current == null) {
            return Optional.empty();
        }
        Map<String, String> carrier = new HashMap<>(2);
        propagator.inject(current.context(), carrier, Map::put);
        String traceparent = carrier.get(TRACEPARENT_HEADER);
        return (traceparent == null || traceparent.isBlank()) ? Optional.empty() : Optional.of(traceparent);
    }

    @Override
    public Optional<String> currentTraceId() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return Optional.empty();
        }
        Span current = tracer.currentSpan();
        if (current == null) {
            return Optional.empty();
        }
        String traceId = current.context().traceId();
        return (traceId == null || traceId.isBlank()) ? Optional.empty() : Optional.of(traceId);
    }

    @Override
    public void runInSpan(String spanName, String parentTraceparent, Map<String, String> tags, Runnable action) {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            action.run();
            return;
        }
        Propagator propagator = propagatorProvider.getIfAvailable();
        Span.Builder builder;
        if (parentTraceparent != null && !parentTraceparent.isBlank() && propagator != null) {
            Map<String, String> carrier = Map.of(TRACEPARENT_HEADER, parentTraceparent);
            builder = propagator.extract(carrier, Map::get);
        } else {
            builder = tracer.spanBuilder();
        }
        builder.name(spanName);
        applyTags(builder, tags);
        Span span = builder.start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            action.run();
        } catch (Throwable ex) {
            span.error(ex);
            throw ex;
        } finally {
            span.end();
        }
    }

    @Override
    public <T> T callInSpan(String spanName, Map<String, String> tags, Supplier<T> action) {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return action.get();
        }
        Span.Builder builder = tracer.spanBuilder().name(spanName);
        applyTags(builder, tags);
        Span span = builder.start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return action.get();
        } catch (Throwable ex) {
            span.error(ex);
            throw ex;
        } finally {
            span.end();
        }
    }

    private static void applyTags(Span.Builder builder, Map<String, String> tags) {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        tags.forEach((key, value) -> {
            if (key != null && !key.isBlank() && value != null) {
                builder.tag(key, value);
            }
        });
    }
}
