package com.example.demo.cache.port;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Technology-agnostic read-cache port used by application services and security policies.
 * <p>
 * <strong>Fail-open LSP contract:</strong> Implementations must treat cache outages or
 * serialization errors as non-fatal — {@link #get} and {@link #getList} return
 * {@link Optional#empty()} so callers transparently fall back to the source of truth
 * (PostgreSQL), and {@link #put}, {@link #evict}, and {@link #evictAll} swallow transport
 * failures after logging and recording metrics.
 */
public interface ReadCache {

    <T> Optional<T> get(String namespace, String key, Class<T> type);

    <T> Optional<List<T>> getList(String namespace, String key, Class<T> elementType);

    void put(String namespace, String key, Object value, Duration ttl);

    void evict(String namespace, String key);

    void evictAll(String namespace, Collection<String> keys);
}
