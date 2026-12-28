package com.example.demo.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Centralizes registration and recording of distributed rate-limiting Micrometer metrics.
 */
@Component
public class RateLimitMetrics {

    public static final String TIER_AUTH = "auth";
    public static final String TIER_API = "api";

    public static final String OUTCOME_ALLOWED = "allowed";
    public static final String OUTCOME_REJECTED = "rejected";
    public static final String OUTCOME_FAIL_OPEN = "fail_open";

    private final MeterRegistry meterRegistry;
    private final Map<String, Map<String, Counter>> requestCounters;
    private final Counter errorsCounter;

    public RateLimitMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.requestCounters = Map.of(
                TIER_AUTH, Map.of(
                        OUTCOME_ALLOWED, registerRequestCounter(TIER_AUTH, OUTCOME_ALLOWED),
                        OUTCOME_REJECTED, registerRequestCounter(TIER_AUTH, OUTCOME_REJECTED),
                        OUTCOME_FAIL_OPEN, registerRequestCounter(TIER_AUTH, OUTCOME_FAIL_OPEN)
                ),
                TIER_API, Map.of(
                        OUTCOME_ALLOWED, registerRequestCounter(TIER_API, OUTCOME_ALLOWED),
                        OUTCOME_REJECTED, registerRequestCounter(TIER_API, OUTCOME_REJECTED),
                        OUTCOME_FAIL_OPEN, registerRequestCounter(TIER_API, OUTCOME_FAIL_OPEN)
                )
        );
        this.errorsCounter = Counter.builder("ratelimit.errors")
                .description("Backing store errors during distributed rate-limit checks")
                .register(meterRegistry);
    }

    public void registerHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("ratelimit.health", healthSupplier)
                .description("Current distributed rate-limiter health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordDecision(String tier, String outcome) {
        Map<String, Counter> tierCounters = requestCounters.get(tier);
        if (tierCounters != null) {
            Counter counter = tierCounters.get(outcome);
            if (counter != null) {
                counter.increment();
                return;
            }
        }
        Counter.builder("ratelimit.requests")
                .tag("tier", tier)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    public void recordError() {
        errorsCounter.increment();
    }

    private Counter registerRequestCounter(String tier, String outcome) {
        return Counter.builder("ratelimit.requests")
                .tag("tier", tier)
                .tag("outcome", outcome)
                .description("Rate-limit decisions partitioned by tier and outcome")
                .register(meterRegistry);
    }
}
