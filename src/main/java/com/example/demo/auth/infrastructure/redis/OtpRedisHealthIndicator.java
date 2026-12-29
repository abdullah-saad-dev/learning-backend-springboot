package com.example.demo.auth.infrastructure.redis;

import com.example.demo.auth.otp.OtpMetrics;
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
 * Non-fatal health indicator for Redis-backed signup OTP storage.
 * Reports {@code UP} when Redis responds and the {@code otp-redis} circuit breaker
 * is {@code CLOSED}, otherwise {@code DEGRADED} (HTTP 200) while signup OTP endpoints
 * fail fast with HTTP 503.
 */
@Component("otpRedisHealthIndicator")
@ConditionalOnProperty(name = "app.otp.store", havingValue = "redis", matchIfMissing = true)
public class OtpRedisHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final StringRedisTemplate redisTemplate;
    private final CircuitBreaker circuitBreaker;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public OtpRedisHealthIndicator(StringRedisTemplate redisTemplate,
                                   @Qualifier("otpRedisCircuitBreaker") CircuitBreaker circuitBreaker,
                                   OtpMetrics metrics) {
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
                    .withDetail("mode", "unavailable")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "OTP Redis circuit breaker is open; signup OTP endpoints return 503")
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
                    .withDetail("mode", "unavailable")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Redis not fully healthy (ping=" + pong + ")")
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "unavailable")
                    .withDetail("circuitState", state.name())
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
