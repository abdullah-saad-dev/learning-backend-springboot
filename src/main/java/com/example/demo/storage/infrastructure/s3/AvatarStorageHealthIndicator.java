package com.example.demo.storage.infrastructure.s3;

import com.example.demo.storage.AvatarStorageMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-fatal health indicator for S3-compatible avatar storage.
 * Reports {@code UP} when the bucket is reachable and the {@code avatar-storage}
 * circuit breaker is {@code CLOSED}, otherwise {@code DEGRADED} (HTTP 200) so the
 * rest of the application keeps serving traffic while admins and Prometheus see the outage.
 */
@Component("avatarStorageHealthIndicator")
public class AvatarStorageHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final S3AvatarStorage avatarStorage;
    private final S3StorageProperties properties;
    private final CircuitBreaker circuitBreaker;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public AvatarStorageHealthIndicator(S3AvatarStorage avatarStorage,
                                        S3StorageProperties properties,
                                        @Qualifier("avatarStorageCircuitBreaker") CircuitBreaker circuitBreaker,
                                        AvatarStorageMetrics metrics) {
        this.avatarStorage = avatarStorage;
        this.properties = properties;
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
                    .withDetail("bucket", properties.bucket())
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Avatar storage circuit breaker is open")
                    .build();
        }
        try {
            boolean ok = avatarStorage.checkHealth();
            if (ok && state == CircuitBreaker.State.CLOSED) {
                healthyGauge.set(1);
                return Health.up()
                        .withDetail("bucket", properties.bucket())
                        .withDetail("circuitState", state.name())
                        .build();
            }
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("bucket", properties.bucket())
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Avatar storage not fully healthy")
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("bucket", properties.bucket())
                    .withDetail("circuitState", state.name())
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
