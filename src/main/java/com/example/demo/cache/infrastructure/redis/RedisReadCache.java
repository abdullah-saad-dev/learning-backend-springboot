package com.example.demo.cache.infrastructure.redis;

import com.example.demo.cache.ReadCacheMetrics;
import com.example.demo.cache.port.ReadCache;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Redis adapter implementing {@link ReadCache} with Jackson 3 JSON serialization,
 * batch eviction, corrupt-entry self-healing, and fail-open protection via the
 * {@code read-cache} Resilience4j circuit breaker.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.cache.store", havingValue = "redis", matchIfMissing = true)
public class RedisReadCache implements ReadCache {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ReadCacheRedisProperties properties;
    private final ReadCacheMetrics metrics;
    private final CircuitBreaker circuitBreaker;

    public RedisReadCache(StringRedisTemplate redisTemplate,
                          ObjectMapper objectMapper,
                          ReadCacheRedisProperties properties,
                          ReadCacheMetrics metrics,
                          @Qualifier("readCacheCircuitBreaker") CircuitBreaker circuitBreaker) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public <T> Optional<T> get(String namespace, String key, Class<T> type) {
        if (key == null || key.isBlank() || type == null) {
            return Optional.empty();
        }
        String fullKey = keyFor(namespace, key);
        String json = fetchRaw(namespace, fullKey);
        if (json == null) {
            return Optional.empty();
        }
        try {
            T value = objectMapper.readValue(json, type);
            if (value == null) {
                metrics.recordMiss(namespace);
                return Optional.empty();
            }
            metrics.recordHit(namespace);
            return Optional.of(value);
        } catch (JacksonException ex) {
            handleCorruptPayload(namespace, key, fullKey, ex);
            return Optional.empty();
        }
    }

    @Override
    public <T> Optional<List<T>> getList(String namespace, String key, Class<T> elementType) {
        if (key == null || key.isBlank() || elementType == null) {
            return Optional.empty();
        }
        String fullKey = keyFor(namespace, key);
        String json = fetchRaw(namespace, fullKey);
        if (json == null) {
            return Optional.empty();
        }
        try {
            JavaType listType = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, elementType);
            List<T> values = objectMapper.readValue(json, listType);
            if (values == null) {
                metrics.recordMiss(namespace);
                return Optional.empty();
            }
            metrics.recordHit(namespace);
            return Optional.of(List.copyOf(values));
        } catch (JacksonException ex) {
            handleCorruptPayload(namespace, key, fullKey, ex);
            return Optional.empty();
        }
    }

    @Override
    public void put(String namespace, String key, Object value, Duration ttl) {
        if (key == null || key.isBlank() || value == null || ttl == null || !ttl.isPositive()) {
            return;
        }
        String fullKey = keyFor(namespace, key);
        String json;
        try {
            json = objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Failed to serialize read-cache entry")
                    .addKeyValue("namespace", namespace)
                    .setCause(ex)
                    .log();
            return;
        }
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.opsForValue().set(fullKey, json, ttl));
        } catch (CallNotPermittedException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Read-cache write skipped because read-cache circuit breaker is open")
                    .addKeyValue("namespace", namespace)
                    .log();
        } catch (RuntimeException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Failed to write read-cache entry to Redis")
                    .addKeyValue("namespace", namespace)
                    .setCause(ex)
                    .log();
        }
    }

    @Override
    public void evict(String namespace, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        evictAll(namespace, List.of(key));
    }

    @Override
    public void evictAll(String namespace, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        Set<String> fullKeys = new LinkedHashSet<>();
        for (String key : keys) {
            if (key != null && !key.isBlank()) {
                fullKeys.add(keyFor(namespace, key));
            }
        }
        if (fullKeys.isEmpty()) {
            return;
        }
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.delete(fullKeys));
            metrics.recordEviction(namespace, fullKeys.size());
        } catch (CallNotPermittedException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Read-cache eviction skipped because read-cache circuit breaker is open")
                    .addKeyValue("namespace", namespace)
                    .addKeyValue("count", fullKeys.size())
                    .log();
        } catch (RuntimeException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Failed to evict read-cache keys from Redis")
                    .addKeyValue("namespace", namespace)
                    .addKeyValue("count", fullKeys.size())
                    .setCause(ex)
                    .log();
        }
    }

    private String fetchRaw(String namespace, String fullKey) {
        String json;
        try {
            json = circuitBreaker.executeSupplier(() -> redisTemplate.opsForValue().get(fullKey));
        } catch (CallNotPermittedException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Read-cache lookup bypassed because read-cache circuit breaker is open")
                    .addKeyValue("namespace", namespace)
                    .log();
            return null;
        } catch (RuntimeException ex) {
            metrics.recordError(namespace);
            log.atWarn()
                    .setMessage("Read-cache lookup failed; falling back to PostgreSQL")
                    .addKeyValue("namespace", namespace)
                    .setCause(ex)
                    .log();
            return null;
        }
        if (json == null || json.isBlank()) {
            metrics.recordMiss(namespace);
            return null;
        }
        return json;
    }

    private void handleCorruptPayload(String namespace, String key, String fullKey, JacksonException ex) {
        log.atWarn()
                .setMessage("Removing unreadable read-cache payload from Redis")
                .addKeyValue("namespace", namespace)
                .addKeyValue("key", key)
                .setCause(ex)
                .log();
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.delete(fullKey));
        } catch (RuntimeException deleteEx) {
            log.atDebug()
                    .setMessage("Could not delete corrupt read-cache key")
                    .addKeyValue("namespace", namespace)
                    .setCause(deleteEx)
                    .log();
        }
        metrics.recordMiss(namespace);
    }

    private String keyFor(String namespace, String key) {
        return properties.keyPrefix() + ":" + namespace + ":" + key;
    }
}
