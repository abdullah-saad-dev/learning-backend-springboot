package com.example.demo.notifications.infrastructure.redis;

import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.sse.SseMetrics;
import com.example.demo.notifications.sse.port.SseLocalDelivery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

/**
 * Redis Pub/Sub inbound adapter that deserializes SSE messages and forwards them
 * strictly through the narrow {@link SseLocalDelivery} port.
 */
@Slf4j
@Component
public class RedisSseMessageListener implements MessageListener {

    private final SseLocalDelivery localDelivery;
    private final ObjectMapper objectMapper;
    private final SseRedisProperties properties;
    private final SseMetrics metrics;

    public RedisSseMessageListener(SseLocalDelivery localDelivery,
                                   ObjectMapper objectMapper,
                                   SseRedisProperties properties,
                                   SseMetrics metrics) {
        this.localDelivery = localDelivery;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        SseRedisProperties.Channels channels = properties.channels();

        try {
            if (channel.equals(channels.notifications())) {
                metrics.recordRedisReceived(SseMetrics.CHANNEL_NOTIFICATIONS);
                NotificationPushEvent event = objectMapper.readValue(body, NotificationPushEvent.class);
                localDelivery.deliverNotification(event);
            } else if (channel.equals(channels.comments())) {
                metrics.recordRedisReceived(SseMetrics.CHANNEL_COMMENTS);
                TaskCommentPushEvent event = objectMapper.readValue(body, TaskCommentPushEvent.class);
                localDelivery.deliverTaskComment(event);
            } else if (channel.equals(channels.evictions())) {
                metrics.recordRedisReceived(SseMetrics.CHANNEL_EVICTIONS);
                SseEvictionMessage eviction = objectMapper.readValue(body, SseEvictionMessage.class);
                if (eviction != null && eviction.connectionId() != null) {
                    localDelivery.evictConnection(eviction.userId(), eviction.connectionId(), eviction.reason());
                }
            } else {
                log.atWarn()
                        .setMessage("Ignoring SSE message from unexpected Redis channel")
                        .addKeyValue("channel", channel)
                        .log();
            }
        } catch (Exception ex) {
            metrics.recordRedisReceiveError();
            log.atWarn()
                    .setMessage("Failed to process Redis SSE message")
                    .addKeyValue("channel", channel)
                    .setCause(ex)
                    .log();
        }
    }
}
