package com.example.demo.cache;

import com.example.demo.cache.port.ReadCache;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Coordinates Cache-Aside reads with per-JVM single-flight request coalescing and
 * bounded TTL jitter to prevent cache stampedes (thundering herd misses) without
 * distributed lock overhead or extra Redis round-trips.
 * <p>
 * Keeps the underlying {@link ReadCache} port narrow and technology-agnostic.
 */
@Component
public class CacheAsideLoader {

    private final ReadCache readCache;
    private final ReadCacheMetrics metrics;
    private final ReadCacheTtlProperties ttlProperties;
    private final DoubleSupplier randomSignedUnit;
    private final ConcurrentHashMap<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();

    @Autowired
    public CacheAsideLoader(ReadCache readCache,
                            ReadCacheMetrics metrics,
                            ReadCacheTtlProperties ttlProperties) {
        this(readCache, metrics, ttlProperties, () -> ThreadLocalRandom.current().nextDouble(-1.0, 1.0));
    }

    public CacheAsideLoader(ReadCache readCache,
                            ReadCacheMetrics metrics,
                            ReadCacheTtlProperties ttlProperties,
                            DoubleSupplier randomSignedUnit) {
        this.readCache = readCache;
        this.metrics = metrics;
        this.ttlProperties = ttlProperties;
        this.randomSignedUnit = randomSignedUnit;
    }

    public <T> T getOrLoad(String namespace, String key, Class<T> type, Duration ttl, Supplier<T> dbLoader) {
        Optional<T> cached = readCache.get(namespace, key, type);
        if (cached.isPresent()) {
            return cached.get();
        }
        return loadSingleFlight(namespace, key, ttl, dbLoader);
    }

    public <T> List<T> getListOrLoad(String namespace,
                                     String key,
                                     Class<T> elementType,
                                     Duration ttl,
                                     Supplier<List<T>> dbLoader) {
        Optional<List<T>> cached = readCache.getList(namespace, key, elementType);
        if (cached.isPresent()) {
            return cached.get();
        }
        return loadSingleFlight(namespace, key, ttl, dbLoader);
    }

    int inFlightCount() {
        return inFlight.size();
    }

    private <R> R loadSingleFlight(String namespace, String key, Duration ttl, Supplier<R> dbLoader) {
        if (key == null || key.isBlank()) {
            return dbLoader.get();
        }
        String flightKey = namespace + ":" + key;
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = inFlight.putIfAbsent(flightKey, created);
        if (existing != null) {
            metrics.recordCoalesced(namespace);
            return awaitResult(existing);
        }

        try {
            R loaded = dbLoader.get();
            if (loaded != null) {
                readCache.put(namespace, key, loaded, applyJitter(ttl));
            }
            created.complete(loaded);
            return loaded;
        } catch (Throwable ex) {
            created.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlight.remove(flightKey, created);
        }
    }

    private static <R> R awaitResult(CompletableFuture<Object> future) {
        try {
            @SuppressWarnings("unchecked")
            R result = (R) future.join();
            return result;
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw ex;
        }
    }

    private Duration applyJitter(Duration ttl) {
        if (ttl == null || !ttl.isPositive()) {
            return ttl;
        }
        double ratio = ttlProperties.effectiveJitterRatio();
        long baseMs = ttl.toMillis();
        if (ratio <= 0.0 || baseMs <= 1L) {
            return ttl;
        }
        double delta = randomSignedUnit.getAsDouble() * ratio;
        long jitteredMs = Math.max(1L, Math.round(baseMs * (1.0 + delta)));
        return Duration.ofMillis(jitteredMs);
    }
}
