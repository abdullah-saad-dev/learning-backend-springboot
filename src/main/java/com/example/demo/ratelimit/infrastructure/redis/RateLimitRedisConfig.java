package com.example.demo.ratelimit.infrastructure.redis;

import com.example.demo.ratelimit.RateLimitProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the {@code rate-limiter} Resilience4j circuit breaker in the shared
 * {@link CircuitBreakerRegistry}.
 */
@Configuration
@EnableConfigurationProperties({RateLimitProperties.class, RateLimitRedisProperties.class})
public class RateLimitRedisConfig {

    public static final String CIRCUIT_BREAKER_NAME = "rate-limiter";

    @Bean("rateLimiterCircuitBreaker")
    CircuitBreaker rateLimiterCircuitBreaker(CircuitBreakerRegistry registry,
                                             RateLimitRedisProperties properties) {
        RateLimitRedisProperties.CircuitBreaker cb = properties.circuitBreaker();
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
