package com.example.demo.notifications.events;

import com.example.demo.notifications.dto.TaskCommentEventPayload;
import com.example.demo.notifications.service.NotificationSseBroker;

import java.util.Set;
import java.util.UUID;

/**
 * Transactional event carrying a live task-comment update addressed strictly to
 * members of the comment's project. Delivered {@code AFTER_COMMIT} by {@link NotificationSseBroker}.
 */
public record TaskCommentPushEvent(
        Set<UUID> recipientIds,
        TaskCommentEventPayload payload
) {
}
