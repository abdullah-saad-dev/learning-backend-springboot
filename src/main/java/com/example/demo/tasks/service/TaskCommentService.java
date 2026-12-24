package com.example.demo.tasks.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.notifications.NotificationService;
import com.example.demo.notifications.NotificationType;
import com.example.demo.notifications.TaskCommentEventPayload;
import com.example.demo.notifications.TaskCommentPushEvent;
import com.example.demo.tasks.dtos.TaskCommentResponse;
import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.entity.TaskComment;
import com.example.demo.tasks.exceptions.CommentNotFoundException;
import com.example.demo.tasks.exceptions.TaskNotFoundException;
import com.example.demo.tasks.repository.TaskCommentRepository;
import com.example.demo.tasks.repository.TaskRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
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

    private static final int SNIPPET_MAX = 160;

    private final TaskCommentRepository commentRepository;
    private final TaskRepository taskRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final AppSecurityContext securityContext;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public TaskCommentService(TaskCommentRepository commentRepository,
                              TaskRepository taskRepository,
                              UserRepository userRepository,
                              NotificationService notificationService,
                              AppSecurityContext securityContext,
                              ApplicationEventPublisher eventPublisher,
                              Clock clock) {
        this.commentRepository = commentRepository;
        this.taskRepository = taskRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.securityContext = securityContext;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    public List<TaskComment> list(UUID taskId) {
        requireVisibleTask(taskId);
        return commentRepository.findByTaskIdWithAuthor(taskId);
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

        UUID projectId = task.getProject().getId();
        String taskLabel = task.getTaskKey() != null ? task.getTaskKey() : task.getTitle();
        String snippet = body.length() > SNIPPET_MAX ? body.substring(0, SNIPPET_MAX - 1) + "…" : body;

        // Parse @mentions strictly against members of this task's project.
        Set<User> projectMembers = task.getProject().getMembersWithRole().keySet();
        Set<User> mentioned = MentionParser.extractMentionedMembers(body, projectMembers);
        Set<UUID> notifiedIds = new HashSet<>();

        for (User member : mentioned) {
            if (!member.getId().equals(userId)) {
                notifiedIds.add(member.getId());
                notificationService.createAndPublish(
                        member.getId(),
                        userId,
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
                        userId,
                        projectId,
                        taskId,
                        saved.getId(),
                        NotificationType.TASK_COMMENTED,
                        "Commented on " + taskLabel,
                        snippet
                );
            }
        }

        eventPublisher.publishEvent(new TaskCommentPushEvent(
                memberIdsOf(task),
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
        eventPublisher.publishEvent(new TaskCommentPushEvent(
                memberIdsOf(task),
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

        boolean isAuthor = comment.getAuthor() != null && userId.equals(comment.getAuthor().getId());
        boolean isManager = comment.getTask().getProject().isManager(userId);
        if (!isAuthor && !isManager && !isAdmin()) {
            throw new AccessDeniedException("Only the comment author or a project manager can delete this comment");
        }
        UUID authorId = comment.getAuthor() != null ? comment.getAuthor().getId() : null;
        String authorUsername = comment.getAuthor() != null ? comment.getAuthor().getUsername() : null;
        Set<UUID> memberIds = memberIdsOf(task);
        commentRepository.delete(comment);
        if (!isAuthor) {
            Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("projectId", task.getProject().getId().toString());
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

    private static Set<UUID> memberIdsOf(Task task) {
        Set<UUID> ids = new HashSet<>();
        if (task.getProject() != null && task.getProject().getMembersWithRole() != null) {
            for (User member : task.getProject().getMembersWithRole().keySet()) {
                if (member != null && member.getId() != null) {
                    ids.add(member.getId());
                }
            }
        }
        return ids;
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
