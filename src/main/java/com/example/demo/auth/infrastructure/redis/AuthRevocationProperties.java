package com.example.demo.auth.infrastructure.redis;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Strongly-typed configuration for Redis-backed immediate JWT revocation and
 * its Resilience4j circuit breaker.
 */
@ConfigurationProperties(prefix = "app.auth.revocation")
public record AuthRevocationProperties(
        String keyPrefix,
        Duration clockSkewBuffer,
        CircuitBreaker circuitBreaker
) {
    public AuthRevocationProperties {
        if (keyPrefix == null || keyPrefix.isBlank()) {
            keyPrefix = "managable:auth:revoked";
        }
        if (clockSkewBuffer == null || clockSkewBuffer.isNegative()) {
            clockSkewBuffer = Duration.ofSeconds(60);
        }
        if (circuitBreaker == null) {
            circuitBreaker = new CircuitBreaker(3, 6, 50f, Duration.ofSeconds(15), 2);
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
