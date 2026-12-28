package com.example.demo.auth.infrastructure.redis;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the {@code auth-revocation} Resilience4j circuit breaker in the shared
 * {@link CircuitBreakerRegistry}.
 */
@Configuration
@EnableConfigurationProperties(AuthRevocationProperties.class)
public class AuthRevocationRedisConfig {

    public static final String CIRCUIT_BREAKER_NAME = "auth-revocation";

    @Bean("authRevocationCircuitBreaker")
    CircuitBreaker authRevocationCircuitBreaker(CircuitBreakerRegistry registry,
                                                AuthRevocationProperties properties) {
        AuthRevocationProperties.CircuitBreaker cb = properties.circuitBreaker();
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
