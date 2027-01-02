package com.example.demo.notifications.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.outbox.OutboxEvent;
import com.example.demo.outbox.OutboxEventCreatedEvent;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.project.Project;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.enums.ProjectRole;
import com.example.demo.tracing.port.TraceContextPropagator;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Synchronous event listener that enqueues email notifications into the PostgreSQL
 * {@code outbox_events} table inside the caller's database transaction:
 * <ul>
 *   <li>When a user is assigned to a task ({@code TASK_CREATED} or {@code TASK_UPDATED} with a new assignee)</li>
 *   <li>When a user becomes a {@code MANAGER} of a project ({@code PROJECT_CREATED}, {@code MEMBER_ADDED}, or {@code MEMBER_ROLE_CHANGED})</li>
 * </ul>
 * Because rows are written atomically with the domain mutation, rolled-back transactions never
 * send emails and committed mutations survive crashes or SMTP outages for retry by
 * {@link com.example.demo.outbox.OutboxRelayService}.
 */
@Slf4j
@Component
public class NotificationEventListener {

    private static final String EMAIL_EVENT_TYPE = "EMAIL_NOTIFICATION";

    private final UserRepository userRepository;
    private final ProjectRepository projectRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final TraceContextPropagator traceContextPropagator;

    public NotificationEventListener(
            UserRepository userRepository,
            ProjectRepository projectRepository,
            OutboxEventRepository outboxEventRepository,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this(userRepository, projectRepository, outboxEventRepository, eventPublisher, clock,
                TraceContextPropagator.NO_OP);
    }

    @Autowired
    public NotificationEventListener(
            UserRepository userRepository,
            ProjectRepository projectRepository,
            OutboxEventRepository outboxEventRepository,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            TraceContextPropagator traceContextPropagator
    ) {
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.traceContextPropagator = traceContextPropagator != null
                ? traceContextPropagator
                : TraceContextPropagator.NO_OP;
    }

    /**
     * Enqueues durable email notification jobs inside the active transaction.
     */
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
            case "PROJECT_CREATED" -> handleProjectCreated(event, changes);
            case "MEMBER_ADDED" -> handleProjectManagerAdded(event, changes, false);
            case "MEMBER_ROLE_CHANGED" -> handleProjectManagerAdded(event, changes, true);
            default -> {
            }
        }
    }

    /**
     * Enqueues a task-assignment email when a task is created with an assignee or updated with a new assignee.
     */
    private void handleTaskAssigned(AuditEvent event, Map<String, Object> changes, boolean isUpdate) {
        String assigneeIdStr = asString(changes.get("assigneeId"));
        if (assigneeIdStr == null || assigneeIdStr.isBlank()) {
            return;
        }
        if (isUpdate) {
            String previousAssigneeIdStr = asString(changes.get("previousAssigneeId"));
            if (Objects.equals(assigneeIdStr, previousAssigneeIdStr)) {
                // Assignee did not change on this task update
                return;
            }
        }

        UUID assigneeId = parseUuid(assigneeIdStr);
        if (assigneeId == null) {
            return;
        }

        Optional<User> assigneeOpt = userRepository.findById(assigneeId);
        if (assigneeOpt.isEmpty()) {
            return;
        }

        User assignee = assigneeOpt.get();
        String taskTitle = Optional.ofNullable(asString(changes.get("title"))).orElse("Untitled task");
        String dueDate = asString(changes.get("dueDate"));
        String projectName = resolveProjectName(parseUuid(asString(changes.get("projectId"))));

        String subject = "Managable: You have been assigned a task — " + taskTitle;
        StringBuilder body = new StringBuilder();
        body.append("Hello ").append(assignee.getUsername()).append(",\n\n")
            .append("You have been assigned a task in Managable:\n\n")
            .append("  • Task: ").append(taskTitle).append("\n");
        if (projectName != null) {
            body.append("  • Project: ").append(projectName).append("\n");
        }
        if (dueDate != null && !dueDate.isBlank()) {
            body.append("  • Due date: ").append(dueDate).append("\n");
        }
        body.append("\nOpen Managable to view the details and track your progress.\n");

        enqueueEmail(event.entityType(), event.entityId(), assignee.getEmail(), subject, body.toString(), "task_assigned");
    }

    /**
     * Enqueues one notification email per initial project manager when a new project is created.
     */
    private void handleProjectCreated(AuditEvent event, Map<String, Object> changes) {
        String projectName = Optional.ofNullable(asString(changes.get("name")))
                .orElseGet(() -> resolveProjectName(event.entityId()));
        String resolvedName = projectName != null ? projectName : "New project";

        Object rawManagerIds = changes.get("managerIds");
        if (rawManagerIds instanceof Iterable<?> iterable) {
            Set<UUID> managerIds = new LinkedHashSet<>();
            for (Object item : iterable) {
                UUID managerId = parseUuid(asString(item));
                if (managerId != null) {
                    managerIds.add(managerId);
                }
            }
            if (!managerIds.isEmpty()) {
                userRepository.findAllById(managerIds)
                        .forEach(manager -> enqueueProjectManagerEmail(event, manager, resolvedName));
            }
            return;
        }

        if (event.actorId() != null) {
            userRepository.findById(event.actorId())
                    .ifPresent(manager -> enqueueProjectManagerEmail(event, manager, resolvedName));
        }
    }

    /**
     * Enqueues a notification email when a user is added to a project as {@code MANAGER}
     * or promoted from {@code MEMBER} to {@code MANAGER}.
     */
    private void handleProjectManagerAdded(AuditEvent event, Map<String, Object> changes, boolean isRoleChange) {
        String role = asString(changes.get("role"));
        if (!ProjectRole.MANAGER.name().equals(role)) {
            return;
        }
        if (isRoleChange) {
            String previousRole = asString(changes.get("previousRole"));
            if (ProjectRole.MANAGER.name().equals(previousRole)) {
                return;
            }
        }

        UUID memberId = parseUuid(asString(changes.get("memberId")));
        if (memberId == null) {
            return;
        }

        Optional<User> userOpt = userRepository.findById(memberId);
        if (userOpt.isEmpty()) {
            return;
        }

        String projectName = Optional.ofNullable(resolveProjectName(event.entityId())).orElse("your project");
        enqueueProjectManagerEmail(event, userOpt.get(), projectName);
    }

    /**
     * Formats and persists a project-manager assignment email job for a given user and project.
     */
    private void enqueueProjectManagerEmail(AuditEvent event, User manager, String projectName) {
        String subject = "Managable: You are now a manager of " + projectName;
        String body = """
                Hello %s,

                You have been assigned as a MANAGER for the project "%s" in Managable.

                As a project manager, you can plan tasks, assign work to members, manage roles, and update project settings.
                """.formatted(manager.getUsername(), projectName);

        enqueueEmail(event.entityType(), event.entityId(), manager.getEmail(), subject, body, "project_manager_assigned");
    }

    /**
     * Inserts a pending email delivery job into {@code outbox_events} within the current transaction.
     */
    private void enqueueEmail(String aggregateType,
                              UUID aggregateId,
                              String recipientEmail,
                              String subject,
                              String body,
                              String notificationType) {
        if (recipientEmail == null || recipientEmail.isBlank() || aggregateId == null) {
            return;
        }
        Instant now = clock.instant();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("to", recipientEmail);
        payload.put("subject", subject);
        payload.put("body", body);
        payload.put("notificationType", notificationType);

        OutboxEvent saved = outboxEventRepository.save(OutboxEvent.builder()
                .aggregateType(aggregateType != null ? aggregateType : "UNKNOWN")
                .aggregateId(aggregateId)
                .eventType(EMAIL_EVENT_TYPE)
                .payload(payload)
                .status(OutboxStatus.PENDING)
                .attempts(0)
                .nextAttemptAt(now)
                .requestId(MDC.get("requestId"))
                .traceparent(traceContextPropagator.currentTraceparent().orElse(null))
                .createdAt(now)
                .build());
        eventPublisher.publishEvent(new OutboxEventCreatedEvent(saved.getId()));

        log.atDebug()
                .setMessage("notification email enqueued in outbox")
                .addKeyValue("type", notificationType)
                .addKeyValue("email", recipientEmail)
                .addKeyValue("aggregateId", aggregateId)
                .log();
    }

    /**
     * Looks up the display name of a project by its identifier, returning {@code null} if not found.
     */
    private String resolveProjectName(UUID projectId) {
        if (projectId == null) {
            return null;
        }
        return projectRepository.findById(projectId)
                .map(Project::getName)
                .orElse(null);
    }

    /**
     * Converts a nullable payload value into its string representation.
     */
    private static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    /**
     * Safely parses a UUID string, returning {@code null} if blank or malformed.
     */
    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
