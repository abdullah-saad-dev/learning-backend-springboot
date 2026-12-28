package com.example.demo.notifications.sse.port;

import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.TaskCommentPushEvent;

import java.util.UUID;

/**
 * Inbound delivery port invoked by cluster listeners (and local fallbacks)
 * to push events or evict streams owned by this JVM replica.
 */
public interface SseLocalDelivery {

    void deliverNotification(NotificationPushEvent event);

    void deliverTaskComment(TaskCommentPushEvent event);

    /**
     * Removes and closes the local emitter matching {@code connectionId}.
     *
     * @return {@code true} if the connection lived on this replica and was evicted
     */
    boolean evictConnection(UUID userId, String connectionId, String reason);
}
