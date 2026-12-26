package com.example.demo.notifications.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.project.Project;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.enums.ProjectRole;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Synchronous listener that converts task assignment and project manager promotion
 * {@link AuditEvent}s into persistent in-app notifications within the same transaction.
 * Live SSE delivery still happens strictly {@code AFTER_COMMIT} via {@link NotificationSseBroker}.
 */
@Component
public class InAppNotificationEventListener {

    private final NotificationService notificationService;
    private final ProjectRepository projectRepository;

    public InAppNotificationEventListener(NotificationService notificationService,
                                          ProjectRepository projectRepository) {
        this.notificationService = notificationService;
        this.projectRepository = projectRepository;
    }

    @EventListener
    @Transactional
    public void onAuditEvent(AuditEvent event) {
        if (event == null || event.action() == null) {
            return;
        }
        Map<String, Object> changes = event.changes() != null ? event.changes() : Map.of();

        switch (event.action()) {
            case "TASK_CREATED" -> handleTaskAssigned(event, changes, false);
            case "TASK_UPDATED" -> handleTaskAssigned(event, changes, true);
            case "MEMBER_ADDED" -> handleProjectManager(event, changes, false);
            case "MEMBER_ROLE_CHANGED" -> handleProjectManager(event, changes, true);
            default -> {
            }
        }
    }

    private void handleTaskAssigned(AuditEvent event, Map<String, Object> changes, boolean isUpdate) {
        String assigneeIdStr = asString(changes.get("assigneeId"));
        if (assigneeIdStr == null || assigneeIdStr.isBlank()) {
            return;
        }
        if (isUpdate && Objects.equals(assigneeIdStr, asString(changes.get("previousAssigneeId")))) {
            return;
        }
        UUID recipientId = parseUuid(assigneeIdStr);
        if (recipientId == null || recipientId.equals(event.actorId())) {
            return;
        }
        UUID projectId = parseUuid(asString(changes.get("projectId")));
        String taskKey = asString(changes.get("taskKey"));
        String taskTitle = asString(changes.get("title"));
        String heading = taskKey != null ? "Assigned you to " + taskKey : "Assigned you a task";
        notificationService.createAndPublish(
                recipientId,
                event.actorId(),
                projectId,
                event.entityId(),
                null,
                NotificationType.TASK_ASSIGNED,
                heading,
                taskTitle
        );
    }

    private void handleProjectManager(AuditEvent event, Map<String, Object> changes, boolean isRoleChange) {
        if (!ProjectRole.MANAGER.name().equals(asString(changes.get("role")))) {
            return;
        }
        if (isRoleChange && ProjectRole.MANAGER.name().equals(asString(changes.get("previousRole")))) {
            return;
        }
        UUID recipientId = parseUuid(asString(changes.get("memberId")));
        if (recipientId == null || recipientId.equals(event.actorId())) {
            return;
        }
        String projectName = event.entityId() != null
                ? projectRepository.findById(event.entityId()).map(Project::getName).orElse("your project")
                : "your project";
        notificationService.createAndPublish(
                recipientId,
                event.actorId(),
                event.entityId(),
                null,
                null,
                NotificationType.PROJECT_MANAGER_PROMOTED,
                "Promoted you to Manager",
                projectName
        );
    }

    private static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
