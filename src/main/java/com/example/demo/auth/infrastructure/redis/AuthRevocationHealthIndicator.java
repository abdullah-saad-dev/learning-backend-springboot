package com.example.demo.auth.infrastructure.redis;

import com.example.demo.auth.revocation.AuthRevocationMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnectionCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-fatal health indicator for Redis-backed immediate JWT revocation.
 * Reports {@code UP} when Redis responds and the {@code auth-revocation} circuit breaker
 * is {@code CLOSED}, otherwise {@code DEGRADED} (HTTP 200) indicating fail-open mode.
 */
@Component("authRevocationHealthIndicator")
public class AuthRevocationHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final StringRedisTemplate redisTemplate;
    private final CircuitBreaker circuitBreaker;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public AuthRevocationHealthIndicator(StringRedisTemplate redisTemplate,
                                         @Qualifier("authRevocationCircuitBreaker") CircuitBreaker circuitBreaker,
                                         AuthRevocationMetrics metrics) {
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
                    .withDetail("mode", "fail-open")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Auth revocation circuit breaker is open; relying on natural JWT TTL")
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
                    .withDetail("mode", "fail-open")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Redis not fully healthy (ping=" + pong + ")")
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "fail-open")
                    .withDetail("circuitState", state.name())
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
