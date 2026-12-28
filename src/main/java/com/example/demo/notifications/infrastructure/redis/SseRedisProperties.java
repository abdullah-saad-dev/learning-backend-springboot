package com.example.demo.notifications.infrastructure.redis;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Strongly-typed configuration for Redis-backed SSE Pub/Sub channels, global
 * connection leases, and the Resilience4j circuit breaker.
 */
@ConfigurationProperties(prefix = "app.sse.redis")
public record SseRedisProperties(
        Channels channels,
        String keyPrefix,
        long connectionLeaseSeconds,
        CircuitBreaker circuitBreaker
) {
    public SseRedisProperties {
        if (channels == null) {
            channels = new Channels(null, null, null);
        }
        if (keyPrefix == null || keyPrefix.isBlank()) {
            keyPrefix = "managable:sse";
        }
        if (connectionLeaseSeconds <= 0) {
            connectionLeaseSeconds = 90L;
        }
        if (circuitBreaker == null) {
            circuitBreaker = new CircuitBreaker(3, 6, 50f, Duration.ofSeconds(15), 2);
        }
    }

    public record Channels(
            String notifications,
            String comments,
            String evictions
    ) {
        public Channels {
            if (notifications == null || notifications.isBlank()) {
                notifications = "managable:sse:notifications";
            }
            if (comments == null || comments.isBlank()) {
                comments = "managable:sse:comments";
            }
            if (evictions == null || evictions.isBlank()) {
                evictions = "managable:sse:evictions";
            }
        }
    }

    public record CircuitBreaker(
            int minimumNumberOfCalls,
            int slidingWindowSize,
            float failureRateThreshold,
            Duration waitDurationInOpenState,
            int permittedNumberOfCallsInHalfOpenState
    ) {
        public CircuitBreaker {
            if (minimumNumberOfCalls <= 0) {
                minimumNumberOfCalls = 3;
            }
            if (slidingWindowSize <= 0) {
                slidingWindowSize = 6;
            }
            if (failureRateThreshold <= 0 || failureRateThreshold > 100) {
                failureRateThreshold = 50f;
            }
            if (waitDurationInOpenState == null || waitDurationInOpenState.isZero() || waitDurationInOpenState.isNegative()) {
                waitDurationInOpenState = Duration.ofSeconds(15);
            }
            if (permittedNumberOfCallsInHalfOpenState <= 0) {
                permittedNumberOfCallsInHalfOpenState = 2;
            }
        }
    }
}
