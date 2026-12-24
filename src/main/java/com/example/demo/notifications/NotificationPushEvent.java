package com.example.demo.notifications;

import java.util.UUID;

/**
 * Published inside the writing transaction and consumed by {@link NotificationSseBroker}
 * strictly after commit so SSE clients never receive notifications for rolled-back writes.
 */
public record NotificationPushEvent(
        UUID recipientId,
        NotificationResponse payload
) {
}
