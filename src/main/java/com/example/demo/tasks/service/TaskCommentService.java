package com.example.demo.tasks.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.common.CursorCodec;
import com.example.demo.notifications.dto.TaskCommentEventPayload;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.service.NotificationService;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.dtos.ProjectMemberSummary;
import com.example.demo.tasks.dtos.CommentPageResponse;
import com.example.demo.tasks.dtos.TaskCommentResponse;
import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.entity.TaskComment;
import com.example.demo.tasks.exceptions.CommentNotFoundException;
import com.example.demo.tasks.exceptions.TaskNotFoundException;
import com.example.demo.tasks.repository.TaskCommentRepository;
import com.example.demo.tasks.repository.TaskRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@Transactional(readOnly = true)
public class TaskCommentService {

    @Value("${app.comments.notification-snippet-max-length:160}")
    private int snippetMaxLength = 160;

    @Value("${app.pagination.comments.default-size:20}")
    private int defaultPageSize = 20;

    @Value("${app.pagination.comments.max-size:50}")
    private int maxPageSize = 50;

    private final TaskCommentRepository commentRepository;
    private final TaskRepository taskRepository;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final AppSecurityContext securityContext;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final Counter commentsCreatedCounter;

    public TaskCommentService(TaskCommentRepository commentRepository,
                              TaskRepository taskRepository,
                              ProjectRepository projectRepository,
                              UserRepository userRepository,
                              NotificationService notificationService,
                              AppSecurityContext securityContext,
                              ApplicationEventPublisher eventPublisher,
                              Clock clock,
                              MeterRegistry meterRegistry) {
        this.commentRepository = commentRepository;
        this.taskRepository = taskRepository;
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.securityContext = securityContext;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.commentsCreatedCounter = Counter.builder("comments.created")
                .description("Total task comments created")
                .register(meterRegistry);
    }

    public CommentPageResponse listPage(UUID taskId, String cursor, Integer size) {
        requireVisibleTask(taskId);
        CursorCodec.Cursor decoded = CursorCodec.decode(cursor);
        int max = Math.max(maxPageSize, 1);
        int def = Math.min(Math.max(defaultPageSize, 1), max);
        int safeSize = size == null ? def : Math.min(Math.max(size, 1), max);

        PageRequest pageable = PageRequest.of(0, safeSize + 1);
        List<TaskComment> fetched = decoded != null
                ? commentRepository.findOlderByTaskIdWithAuthor(taskId, decoded.createdAt(), decoded.id(), pageable)
                : commentRepository.findLatestByTaskIdWithAuthor(taskId, pageable);

        boolean hasMore = fetched.size() > safeSize;
        List<TaskComment> slice = hasMore ? fetched.subList(0, safeSize) : fetched;
        String nextCursor = hasMore && !slice.isEmpty()
                ? CursorCodec.encode(slice.getLast().getCreatedAt(), slice.getLast().getId())
                : null;

        List<TaskComment> chronological = new ArrayList<>(slice);
        Collections.reverse(chronological);

        return new CommentPageResponse(
                TaskCommentResponse.of(chronological),
                safeSize,
                nextCursor,
                hasMore
        );
    }

    @Transactional
    public TaskComment create(UUID taskId, String rawBody) {
        UUID userId = securityContext.getCurrentUserId();
        Task task = requireVisibleTask(taskId);
        String body = rawBody.trim();
        User author = userRepository.findById(userId).orElseThrow(() -> new TaskNotFoundException(taskId));

        TaskComment saved = commentRepository.saveAndFlush(TaskComment.builder()
                .task(task)
                .author(author)
                .body(body)
                .createdAt(clock.instant())
                .build());
        commentsCreatedCounter.increment();

        UUID projectId = task.getProject().getId();
        String taskLabel = task.getTaskKey() != null ? task.getTaskKey() : task.getTitle();
        int maxLen = Math.max(snippetMaxLength, 1);
        String snippet = body.length() > maxLen ? body.substring(0, maxLen - 1) + "…" : body;

        // Parse @mentions strictly against a lightweight projection of project members.
        List<ProjectMemberSummary> projectMembers = projectRepository.findMemberSummaries(projectId);
        Set<ProjectMemberSummary> mentioned = MentionParser.extractMentionedSummaries(body, projectMembers);
        Set<UUID> notifiedIds = new HashSet<>();

        for (ProjectMemberSummary member : mentioned) {
            if (!member.id().equals(userId)) {
                notifiedIds.add(member.id());
                notificationService.createAndPublish(
                        member.id(),
                        author,
                        projectId,
                        taskId,
                        saved.getId(),
                        NotificationType.TASK_MENTIONED,
                        "Mentioned you in " + taskLabel,
                        snippet
                );
            }
        }

        // Notify the task assignee of the comment unless they authored it or were already @mentioned.
        if (task.getAssignee() != null) {
            UUID assigneeId = task.getAssignee().getId();
            if (!assigneeId.equals(userId) && !notifiedIds.contains(assigneeId)) {
                notificationService.createAndPublish(
                        assigneeId,
                        author,
                        projectId,
                        taskId,
                        saved.getId(),
                        NotificationType.TASK_COMMENTED,
                        "Commented on " + taskLabel,
                        snippet
                );
            }
        }

        Set<UUID> memberIds = new HashSet<>();
        for (ProjectMemberSummary member : projectMembers) {
            if (member != null && member.id() != null) {
                memberIds.add(member.id());
            }
        }
        eventPublisher.publishEvent(new TaskCommentPushEvent(
                memberIds,
                new TaskCommentEventPayload("CREATED", taskId, saved.getId(), TaskCommentResponse.of(saved))));
        log.atInfo()
                .setMessage("comment created")
                .addKeyValue("taskId", taskId)
                .addKeyValue("commentId", saved.getId())
                .addKeyValue("actorId", userId)
                .log();
        return saved;
    }

    @Transactional
    public TaskComment update(UUID taskId, UUID commentId, String rawBody) {
        UUID userId = securityContext.getCurrentUserId();
        Task task = requireVisibleTask(taskId);
        TaskComment comment = commentRepository.findByIdAndTaskIdWithAuthor(commentId, taskId)
                .orElseThrow(() -> new CommentNotFoundException(commentId));

        boolean isAuthor = comment.getAuthor() != null && userId.equals(comment.getAuthor().getId());
        if (!isAuthor) {
            throw new AccessDeniedException("Only the comment author can edit this comment");
        }
        comment.setBody(rawBody.trim());
        comment.setUpdatedAt(clock.instant());
        TaskComment saved = commentRepository.saveAndFlush(comment);
        UUID projectId = task.getProject().getId();
        eventPublisher.publishEvent(new TaskCommentPushEvent(
                new HashSet<>(projectRepository.findMemberIds(projectId)),
                new TaskCommentEventPayload("UPDATED", taskId, saved.getId(), TaskCommentResponse.of(saved))));
        log.atInfo()
                .setMessage("comment updated")
                .addKeyValue("taskId", taskId)
                .addKeyValue("commentId", saved.getId())
                .addKeyValue("actorId", userId)
                .log();
        return saved;
    }

    @Transactional
    public void delete(UUID taskId, UUID commentId) {
        UUID userId = securityContext.getCurrentUserId();
        Task task = requireVisibleTask(taskId);
        TaskComment comment = commentRepository.findByIdAndTaskIdWithAuthor(commentId, taskId)
                .orElseThrow(() -> new CommentNotFoundException(commentId));

        UUID projectId = task.getProject().getId();
        boolean isAuthor = comment.getAuthor() != null && userId.equals(comment.getAuthor().getId());
        boolean isManager = projectRepository.isManager(projectId, userId);
        if (!isAuthor && !isManager && !isAdmin()) {
            throw new AccessDeniedException("Only the comment author or a project manager can delete this comment");
        }
        UUID authorId = comment.getAuthor() != null ? comment.getAuthor().getId() : null;
        String authorUsername = comment.getAuthor() != null ? comment.getAuthor().getUsername() : null;
        Set<UUID> memberIds = new HashSet<>(projectRepository.findMemberIds(projectId));
        commentRepository.delete(comment);
        if (!isAuthor) {
            Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("projectId", projectId.toString());
            changes.put("commentId", commentId.toString());
            changes.put("title", task.getTitle());
            if (task.getTaskKey() != null) {
                changes.put("taskKey", task.getTaskKey());
            }
            if (authorId != null) {
                changes.put("authorId", authorId.toString());
            }
            if (authorUsername != null) {
                changes.put("authorUsername", authorUsername);
            }
            eventPublisher.publishEvent(new AuditEvent("TASK_COMMENT_DELETED", "TASK", taskId, userId, changes));
        }
        eventPublisher.publishEvent(new TaskCommentPushEvent(
                memberIds,
                new TaskCommentEventPayload("DELETED", taskId, commentId, null)));
        log.atInfo()
                .setMessage("comment deleted")
                .addKeyValue("taskId", taskId)
                .addKeyValue("commentId", commentId)
                .addKeyValue("actorId", userId)
                .addKeyValue("moderated", !isAuthor)
                .log();
    }

    private Task requireVisibleTask(UUID taskId) {
        UUID userId = securityContext.getCurrentUserId();
        return taskRepository.findByIdAndUserId(taskId, userId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
    }

    private boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
