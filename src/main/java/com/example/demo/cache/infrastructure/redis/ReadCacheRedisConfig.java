package com.example.demo.cache.infrastructure.redis;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the {@code read-cache} Resilience4j circuit breaker in the shared
 * {@link CircuitBreakerRegistry} when {@code app.cache.store=redis} (default).
 */
@Configuration
@ConditionalOnProperty(name = "app.cache.store", havingValue = "redis", matchIfMissing = true)
@EnableConfigurationProperties(ReadCacheRedisProperties.class)
public class ReadCacheRedisConfig {

    public static final String CIRCUIT_BREAKER_NAME = "read-cache";

    @Bean("readCacheCircuitBreaker")
    CircuitBreaker readCacheCircuitBreaker(CircuitBreakerRegistry registry,
                                           ReadCacheRedisProperties properties) {
        ReadCacheRedisProperties.CircuitBreaker cb = properties.circuitBreaker();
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
