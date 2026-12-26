package com.example.demo.notifications.events;

import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.service.NotificationSseBroker;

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
