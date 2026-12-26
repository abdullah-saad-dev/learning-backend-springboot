package com.example.demo.notifications.dto;

import com.example.demo.auth.entity.User;
import com.example.demo.notifications.entity.Notification;
import com.example.demo.notifications.enums.NotificationType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record NotificationResponse(
        UUID id,
        NotificationType type,
        String title,
        String body,
        UUID actorId,
        String actorUsername,
        UUID projectId,
        UUID taskId,
        UUID commentId,
        boolean read,
        Instant readAt,
        Instant createdAt
) {
    public static NotificationResponse of(Notification n) {
        User actor = n.getActor();
        return new NotificationResponse(
                n.getId(),
                n.getType(),
                n.getTitle(),
                n.getBody(),
                actor != null ? actor.getId() : null,
                actor != null ? actor.getUsername() : null,
                n.getProjectId(),
                n.getTaskId(),
                n.getCommentId(),
                n.getReadAt() != null,
                n.getReadAt(),
                n.getCreatedAt()
        );
    }

    public static List<NotificationResponse> of(List<Notification> list) {
        return list.stream().map(NotificationResponse::of).toList();
    }
}
