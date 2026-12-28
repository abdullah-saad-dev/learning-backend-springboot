package com.example.demo.notifications.infrastructure.redis;

import com.example.demo.notifications.sse.SseMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnectionCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-fatal health indicator for Redis-backed SSE fan-out.
 * <p>
 * Reports {@code UP} when Redis responds, the Pub/Sub listener container is running,
 * and the {@code sse-redis} circuit breaker is {@code CLOSED}. Otherwise reports
 * {@code DEGRADED} (mapped to HTTP 200 in {@code application.properties}) so load
 * balancers keep routing traffic while admins and Prometheus see the outage.
 */
@Component("sseRedisHealthIndicator")
public class SseRedisHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final StringRedisTemplate redisTemplate;
    private final CircuitBreaker circuitBreaker;
    private final RedisMessageListenerContainer listenerContainer;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public SseRedisHealthIndicator(StringRedisTemplate redisTemplate,
                                   @Qualifier("sseRedisCircuitBreaker") CircuitBreaker circuitBreaker,
                                   RedisMessageListenerContainer listenerContainer,
                                   SseMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.circuitBreaker = circuitBreaker;
        this.listenerContainer = listenerContainer;
        metrics.registerRedisHealthGauge(healthyGauge::get);
        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            CircuitBreaker.State toState = event.getStateTransition().getToState();
            healthyGauge.set(toState == CircuitBreaker.State.CLOSED ? 1 : 0);
        });
    }

    @Override
    public Health health() {
        CircuitBreaker.State state = circuitBreaker.getState();
        boolean listenerRunning = listenerContainer.isRunning();

        if (state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "local-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("listenerRunning", listenerRunning)
                    .withDetail("reason", "Redis circuit breaker is open; SSE operating in local fallback mode")
                    .build();
        }

        try {
            String pong = redisTemplate.execute(RedisConnectionCommands::ping);
            if ("PONG".equalsIgnoreCase(pong) && listenerRunning && state == CircuitBreaker.State.CLOSED) {
                healthyGauge.set(1);
                return Health.up()
                        .withDetail("mode", "redis")
                        .withDetail("circuitState", state.name())
                        .withDetail("listenerRunning", true)
                        .build();
            }
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "local-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("listenerRunning", listenerRunning)
                    .withDetail("reason", "Redis not fully healthy (ping=" + pong + ")")
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "local-fallback")
                    .withDetail("circuitState", state.name())
                    .withDetail("listenerRunning", listenerRunning)
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
