package com.example.demo.outbox.infrastructure.kafka;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares the primary outbox email Kafka topic and registers the
 * {@code outbox-kafka} Resilience4j circuit breaker in the shared registry.
 */
@Configuration
@EnableKafka
@EnableConfigurationProperties(OutboxKafkaProperties.class)
public class OutboxKafkaConfig {

    public static final String CIRCUIT_BREAKER_NAME = "outbox-kafka";

    @Bean
    NewTopic outboxEmailTopic(OutboxKafkaProperties properties) {
        return TopicBuilder.name(properties.emailTopic())
                .partitions(properties.partitions())
                .replicas(1)
                .build();
    }

    @Bean
    NewTopic outboxUserDeletedTopic(OutboxKafkaProperties properties) {
        return TopicBuilder.name(properties.userDeletedTopic())
                .partitions(properties.partitions())
                .replicas(1)
                .build();
    }

    @Bean("outboxKafkaCircuitBreaker")
    CircuitBreaker outboxKafkaCircuitBreaker(CircuitBreakerRegistry registry,
                                             OutboxKafkaProperties properties) {
        OutboxKafkaProperties.CircuitBreaker cb = properties.circuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .minimumNumberOfCalls(cb.minimumNumberOfCalls())
                .slidingWindowSize(cb.slidingWindowSize())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(cb.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(cb.permittedNumberOfCallsInHalfOpenState())
                .build();
        return registry.circuitBreaker(CIRCUIT_BREAKER_NAME, config);
    }
}
