package com.example.demo.notifications.infrastructure.redis;

import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.sse.SseMetrics;
import com.example.demo.notifications.sse.port.SseEventPublisher;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Redis Pub/Sub adapter implementing {@link SseEventPublisher}, protected by the
 * shared Resilience4j {@code sse-redis} circuit breaker so outages short-circuit
 * immediately instead of blocking on socket timeouts.
 */
@Component
public class RedisSseEventPublisher implements SseEventPublisher {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final SseRedisProperties properties;
    private final SseMetrics metrics;
    private final CircuitBreaker circuitBreaker;

    public RedisSseEventPublisher(StringRedisTemplate redisTemplate,
                                  ObjectMapper objectMapper,
                                  SseRedisProperties properties,
                                  SseMetrics metrics,
                                  @Qualifier("sseRedisCircuitBreaker") CircuitBreaker circuitBreaker) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public void publishNotification(NotificationPushEvent event) {
        publish(properties.channels().notifications(), SseMetrics.CHANNEL_NOTIFICATIONS, event);
    }

    @Override
    public void publishTaskComment(TaskCommentPushEvent event) {
        publish(properties.channels().comments(), SseMetrics.CHANNEL_COMMENTS, event);
    }

    @Override
    public void publishEviction(SseEvictionMessage message) {
        publish(properties.channels().evictions(), SseMetrics.CHANNEL_EVICTIONS, message);
    }

    private void publish(String channel, String channelTag, Object payload) {
        String json = objectMapper.writeValueAsString(payload);
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.convertAndSend(channel, json));
            metrics.recordRedisPublished(channelTag);
        } catch (CallNotPermittedException ex) {
            // Circuit is open — Resilience4j already records not_permitted_calls.
            throw ex;
        } catch (RuntimeException ex) {
            metrics.recordRedisPublishError(channelTag);
            throw ex;
        }
    }
}
