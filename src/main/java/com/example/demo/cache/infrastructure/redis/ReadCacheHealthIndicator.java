package com.example.demo.cache.infrastructure.redis;

import com.example.demo.cache.ReadCacheMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnectionCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-fatal health indicator for the Redis distributed read cache.
 * Reports {@code UP} when Redis responds and the {@code read-cache} circuit breaker is
 * {@code CLOSED}, otherwise {@code DEGRADED} (HTTP 200) while reads fall back cleanly
 * to PostgreSQL.
 */
@Component("readCacheHealthIndicator")
@ConditionalOnProperty(name = "app.cache.store", havingValue = "redis", matchIfMissing = true)
public class ReadCacheHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final StringRedisTemplate redisTemplate;
    private final CircuitBreaker circuitBreaker;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public ReadCacheHealthIndicator(StringRedisTemplate redisTemplate,
                                    @Qualifier("readCacheCircuitBreaker") CircuitBreaker circuitBreaker,
                                    ReadCacheMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.circuitBreaker = circuitBreaker;
        metrics.registerHealthGauge(healthyGauge::get);
        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            CircuitBreaker.State toState = event.getStateTransition().getToState();
            healthyGauge.set(toState == CircuitBreaker.State.CLOSED ? 1 : 0);
        });
    }

    @Override
    public Health health() {
        CircuitBreaker.State state = circuitBreaker.getState();
        if (state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "db-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Read-cache circuit breaker is open; reads fall back to PostgreSQL")
                    .build();
        }
        try {
            String pong = redisTemplate.execute(RedisConnectionCommands::ping);
            if ("PONG".equalsIgnoreCase(pong) && state == CircuitBreaker.State.CLOSED) {
                healthyGauge.set(1);
                return Health.up()
                        .withDetail("mode", "redis")
                        .withDetail("circuitState", state.name())
                        .build();
            }
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "db-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Redis not fully healthy (ping=" + pong + ")")
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "db-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
