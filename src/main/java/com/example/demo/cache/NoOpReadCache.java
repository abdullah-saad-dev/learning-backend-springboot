package com.example.demo.cache;

import com.example.demo.cache.port.ReadCache;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * No-op {@link ReadCache} adapter enabled when {@code app.cache.store=noop}.
 * Honors the same fail-open contract so callers read directly from PostgreSQL.
 */
@Component
@ConditionalOnProperty(name = "app.cache.store", havingValue = "noop")
public class NoOpReadCache implements ReadCache {

    @Override
    public <T> Optional<T> get(String namespace, String key, Class<T> type) {
        return Optional.empty();
    }

    @Override
    public <T> Optional<List<T>> getList(String namespace, String key, Class<T> elementType) {
        return Optional.empty();
    }

    @Override
    public void put(String namespace, String key, Object value, Duration ttl) {
        // Intentional no-op
    }

    @Override
    public void evict(String namespace, String key) {
        // Intentional no-op
    }

    @Override
    public void evictAll(String namespace, Collection<String> keys) {
        // Intentional no-op
    }
}
