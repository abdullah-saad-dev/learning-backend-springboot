package com.example.demo.notifications.sse.port;

import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;

/**
 * Outbound port for broadcasting SSE notifications, task comment updates, and
 * cross-replica connection eviction commands across application instances.
 * <p>
 * Contract: implementations throw a runtime exception on transport failure so
 * callers can consistently apply local fallback policies.
 */
public interface SseEventPublisher {

    void publishNotification(NotificationPushEvent event);

    void publishTaskComment(TaskCommentPushEvent event);

    void publishEviction(SseEvictionMessage message);
}
