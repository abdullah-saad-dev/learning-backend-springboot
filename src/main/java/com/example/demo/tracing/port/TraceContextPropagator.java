package com.example.demo.tracing.port;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Technology-agnostic distributed tracing port used by application services, filters,
 * and adapters to read/propagate W3C {@code traceparent} headers and create lightweight
 * child spans without importing Micrometer Tracing or OpenTelemetry SDK classes.
 */
public interface TraceContextPropagator {

    TraceContextPropagator NO_OP = new NoOpTraceContextPropagator();

    Optional<String> currentTraceparent();

    Optional<String> currentTraceId();

    void runInSpan(String spanName, String parentTraceparent, Map<String, String> tags, Runnable action);

    <T> T callInSpan(String spanName, Map<String, String> tags, Supplier<T> action);

    final class NoOpTraceContextPropagator implements TraceContextPropagator {
        private NoOpTraceContextPropagator() {
        }

        @Override
        public Optional<String> currentTraceparent() {
            return Optional.empty();
        }

        @Override
        public Optional<String> currentTraceId() {
            return Optional.empty();
        }

        @Override
        public void runInSpan(String spanName, String parentTraceparent, Map<String, String> tags, Runnable action) {
            action.run();
        }

        @Override
        public <T> T callInSpan(String spanName, Map<String, String> tags, Supplier<T> action) {
            return action.get();
        }
    }
}
