package com.example.demo.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Centralizes registration and recording of distributed read-cache Micrometer meters
 * using strictly bounded namespace and outcome tags.
 */
@Component
public class ReadCacheMetrics {

    public static final String OUTCOME_HIT = "hit";
    public static final String OUTCOME_MISS = "miss";
    public static final String OUTCOME_ERROR = "error";

    private static final String[] OUTCOMES = {OUTCOME_HIT, OUTCOME_MISS, OUTCOME_ERROR};

    private final MeterRegistry meterRegistry;
    private final Map<String, Map<String, Counter>> requestCounters;
    private final Map<String, Counter> evictionCounters;
    private final Map<String, Counter> coalescedCounters;

    public ReadCacheMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        Map<String, Map<String, Counter>> reqMap = new HashMap<>();
        Map<String, Counter> evictMap = new HashMap<>();
        Map<String, Counter> coalescedMap = new HashMap<>();
        for (String namespace : CacheNamespaces.ALL) {
            Map<String, Counter> outcomeMap = new HashMap<>();
            for (String outcome : OUTCOMES) {
                outcomeMap.put(outcome, Counter.builder("cache.requests")
                        .tag("cache", namespace)
                        .tag("outcome", outcome)
                        .description("Read-cache lookup outcomes partitioned by namespace")
                        .register(meterRegistry));
            }
            reqMap.put(namespace, Map.copyOf(outcomeMap));
            evictMap.put(namespace, Counter.builder("cache.evictions")
                    .tag("cache", namespace)
                    .description("Explicit read-cache key evictions partitioned by namespace")
                    .register(meterRegistry));
            coalescedMap.put(namespace, Counter.builder("cache.coalesced")
                    .tag("cache", namespace)
                    .description("Concurrent cache-miss reads coalesced into an in-flight single-flight load")
                    .register(meterRegistry));
        }
        this.requestCounters = Map.copyOf(reqMap);
        this.evictionCounters = Map.copyOf(evictMap);
        this.coalescedCounters = Map.copyOf(coalescedMap);
    }

    public void registerHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("cache.health", healthSupplier)
                .description("Current distributed read-cache health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordHit(String namespace) {
        recordRequest(namespace, OUTCOME_HIT);
    }

    public void recordMiss(String namespace) {
        recordRequest(namespace, OUTCOME_MISS);
    }

    public void recordError(String namespace) {
        recordRequest(namespace, OUTCOME_ERROR);
    }

    public void recordCoalesced(String namespace) {
        Counter counter = coalescedCounters.get(namespace);
        if (counter != null) {
            counter.increment();
            return;
        }
        Counter.builder("cache.coalesced")
                .tag("cache", namespace)
                .description("Concurrent cache-miss reads coalesced into an in-flight single-flight load")
                .register(meterRegistry)
                .increment();
    }

    public void recordEviction(String namespace, int count) {
        if (count <= 0) {
            return;
        }
        Counter counter = evictionCounters.get(namespace);
        if (counter != null) {
            counter.increment(count);
            return;
        }
        Counter.builder("cache.evictions")
                .tag("cache", namespace)
                .description("Explicit read-cache key evictions partitioned by namespace")
                .register(meterRegistry)
                .increment(count);
    }

    private void recordRequest(String namespace, String outcome) {
        Map<String, Counter> outcomeCounters = requestCounters.get(namespace);
        if (outcomeCounters != null) {
            Counter counter = outcomeCounters.get(outcome);
            if (counter != null) {
                counter.increment();
                return;
            }
        }
        Counter.builder("cache.requests")
                .tag("cache", namespace)
                .tag("outcome", outcome)
                .description("Read-cache lookup outcomes partitioned by namespace")
                .register(meterRegistry)
                .increment();
    }
}
