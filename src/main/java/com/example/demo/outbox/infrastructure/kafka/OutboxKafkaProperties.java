package com.example.demo.outbox.infrastructure.kafka;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Strongly-typed configuration for the Kafka outbox producer, non-blocking retry
 * consumer, and Resilience4j circuit breaker.
 */
@ConfigurationProperties(prefix = "app.outbox.kafka")
public record OutboxKafkaProperties(
        String emailTopic,
        String userDeletedTopic,
        int partitions,
        String consumerGroup,
        String userDeletedConsumerGroup,
        Duration sendTimeout,
        Retry retry,
        CircuitBreaker circuitBreaker
) {
    public OutboxKafkaProperties {
        if (emailTopic == null || emailTopic.isBlank()) {
            emailTopic = "managable.outbox.emails";
        }
        if (userDeletedTopic == null || userDeletedTopic.isBlank()) {
            userDeletedTopic = "managable.users.deleted";
        }
        if (partitions < 1) {
            partitions = 3;
        }
        if (consumerGroup == null || consumerGroup.isBlank()) {
            consumerGroup = "managable-email-workers";
        }
        if (userDeletedConsumerGroup == null || userDeletedConsumerGroup.isBlank()) {
            userDeletedConsumerGroup = "managable-account-cleanup-workers";
        }
        if (sendTimeout == null || sendTimeout.isZero() || sendTimeout.isNegative()) {
            sendTimeout = Duration.ofSeconds(5);
        }
        if (retry == null) {
            retry = new Retry(4, 30_000L, 4.0, 600_000L);
        }
        if (circuitBreaker == null) {
            circuitBreaker = new CircuitBreaker(3, 6, 50f, Duration.ofSeconds(15), 2);
        }
    }

    public record Retry(
            int attempts,
            long initialDelayMs,
            double multiplier,
            long maxDelayMs
    ) {
        public Retry {
            if (attempts < 1) {
                attempts = 4;
            }
            if (initialDelayMs < 1) {
                initialDelayMs = 30_000L;
            }
            if (multiplier < 1.0) {
                multiplier = 1.0;
            }
            if (maxDelayMs < initialDelayMs) {
                maxDelayMs = initialDelayMs;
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
