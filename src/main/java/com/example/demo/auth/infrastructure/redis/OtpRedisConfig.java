package com.example.demo.auth.infrastructure.redis;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the {@code otp-redis} Resilience4j circuit breaker in the shared
 * {@link CircuitBreakerRegistry} when {@code app.otp.store=redis} (default).
 */
@Configuration
@ConditionalOnProperty(name = "app.otp.store", havingValue = "redis", matchIfMissing = true)
@EnableConfigurationProperties(OtpRedisProperties.class)
public class OtpRedisConfig {

    public static final String CIRCUIT_BREAKER_NAME = "otp-redis";

    @Bean("otpRedisCircuitBreaker")
    CircuitBreaker otpRedisCircuitBreaker(CircuitBreakerRegistry registry,
                                          OtpRedisProperties properties) {
        OtpRedisProperties.CircuitBreaker cb = properties.circuitBreaker();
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
