package com.example.demo.notifications.infrastructure.redis;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.util.List;

/**
 * Wires the Redis Pub/Sub listener container subscribing this replica to the
 * shared static SSE channels once at startup, plus the Resilience4j circuit breaker
 * protecting outbound Redis calls.
 */
@Configuration
@EnableConfigurationProperties(SseRedisProperties.class)
public class SseRedisConfig {

    public static final String CIRCUIT_BREAKER_NAME = "sse-redis";

    @Bean("sseRedisCircuitBreaker")
    CircuitBreaker sseRedisCircuitBreaker(CircuitBreakerRegistry registry,
                                          SseRedisProperties properties) {
        SseRedisProperties.CircuitBreaker cb = properties.circuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .minimumNumberOfCalls(cb.minimumNumberOfCalls())
                .slidingWindowSize(cb.slidingWindowSize())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(cb.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(cb.permittedNumberOfCallsInHalfOpenState())
                .build();
        return registry.circuitBreaker(CIRCUIT_BREAKER_NAME, config);
    }

    @Bean
    RedisMessageListenerContainer sseRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            RedisSseMessageListener messageListener,
            SseRedisProperties properties) {
        SseRedisProperties.Channels channels = properties.channels();
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.setRecoveryInterval(2000L);
        container.addMessageListener(
                messageListener,
                List.of(
                        new ChannelTopic(channels.notifications()),
                        new ChannelTopic(channels.comments()),
                        new ChannelTopic(channels.evictions())
                )
        );
        return container;
    }
}
