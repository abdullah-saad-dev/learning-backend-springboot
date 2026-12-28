package com.example.demo.notifications.infrastructure.redis;

import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.sse.SseMetrics;
import com.example.demo.notifications.sse.port.SseEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Redis Pub/Sub adapter implementing {@link SseEventPublisher}.
 * Serializes payloads with Jackson 3 and propagates transport errors after counting them
 * so the application coordinator can execute its local fallback policy.
 */
@Component
public class RedisSseEventPublisher implements SseEventPublisher {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final SseRedisProperties properties;
    private final SseMetrics metrics;

    public RedisSseEventPublisher(StringRedisTemplate redisTemplate,
                                  ObjectMapper objectMapper,
                                  SseRedisProperties properties,
                                  SseMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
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
        try {
            String json = objectMapper.writeValueAsString(payload);
            redisTemplate.convertAndSend(channel, json);
            metrics.recordRedisPublished(channelTag);
        } catch (RuntimeException ex) {
            metrics.recordRedisPublishError(channelTag);
            throw ex;
        }
    }
}
