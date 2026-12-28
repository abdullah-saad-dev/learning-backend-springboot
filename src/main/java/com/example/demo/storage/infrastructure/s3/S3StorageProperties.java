package com.example.demo.storage.infrastructure.s3;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Strongly-typed configuration for S3-compatible avatar object storage
 * (MinIO locally, AWS S3 / Cloudflare R2 in production) and its Resilience4j circuit breaker.
 */
@ConfigurationProperties(prefix = "app.storage.s3")
public record S3StorageProperties(
        String endpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        boolean pathStyleAccess,
        String publicBaseUrl,
        boolean autoCreateBucket,
        CircuitBreaker circuitBreaker
) {
    public S3StorageProperties {
        if (region == null || region.isBlank()) {
            region = "us-east-1";
        }
        if (bucket == null || bucket.isBlank()) {
            bucket = "managable-avatars";
        }
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
            publicBaseUrl = "/avatars";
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
