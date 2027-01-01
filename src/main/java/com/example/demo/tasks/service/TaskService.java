package com.example.demo.tasks.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.project.Project;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.ProjectSecurity;
import com.example.demo.project.exceptions.ProjectNotFoundException;
import com.example.demo.tasks.dtos.TaskSummaryResponse;
import com.example.demo.tasks.dtos.UpdateTaskRequest;
import com.example.demo.tasks.dtos.UpdateTaskStatusRequest;
import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import com.example.demo.tasks.exceptions.InvalidAssigneeException;
import com.example.demo.tasks.exceptions.TaskConflictException;
import com.example.demo.tasks.exceptions.TaskNotFoundException;
import com.example.demo.tasks.repository.TaskRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class TaskService {
    @Value("${app.search.trgm-word-threshold:0.45}")
    private double trgmWordThreshold = 0.45;

    private final TaskRepository taskRepository;
    private final ProjectRepository projectRepository;
    private final ProjectSecurity projectSecurity;
    private final UserRepository userRepository;
    private final Clock clock;
    private final AppSecurityContext securityContext;
    private final ApplicationEventPublisher eventPublisher;

    public TaskService(TaskRepository taskRepository, ProjectRepository projectRepository,
                       ProjectSecurity projectSecurity,
                       UserRepository userRepository, Clock clock, AppSecurityContext securityContext,
                       ApplicationEventPublisher eventPublisher) {
        this.taskRepository = taskRepository;
        this.projectRepository = projectRepository;
        this.projectSecurity = projectSecurity;
        this.userRepository = userRepository;
        this.clock = clock;
        this.securityContext = securityContext;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Loads a single task visible to the current user, or throws {@link TaskNotFoundException}.
     */
    public Task findById(UUID id) {
        return read(id);
    }

    /**
     * Creates a new task inside a project the current user belongs to, verifies that any assignee
     * is also a member of that project, and publishes a {@code TASK_CREATED} event.
     */
    @Transactional
    public Task create(UUID projectId, String title, String details, boolean done,
                       LocalDate dueDate, UUID assigneeId) {
        return create(projectId, title, details, done, dueDate, assigneeId, null, null);
    }

    @Transactional
    public Task create(UUID projectId, String title, String details, Boolean done,
                       LocalDate dueDate, UUID assigneeId, TaskStatus status, TaskPriority priority) {
        UUID userId = securityContext.getCurrentUserId();
        Project project = projectRepository.findByIdAndUserId(projectId, userId)
                .orElseThrow(() -> new ProjectNotFoundException("no project with id " + projectId));

        TaskStatus resolvedStatus = status != null
                ? status
                : (Boolean.TRUE.equals(done) ? TaskStatus.DONE : TaskStatus.TODO);
        TaskPriority resolvedPriority = priority != null ? priority : TaskPriority.NONE;
        Integer taskNumber = projectRepository.allocateNextTaskNumber(projectId);
        if (taskNumber == null) {
            throw new ProjectNotFoundException("no project with id " + projectId);
        }

        Task saved = taskRepository.saveAndFlush(Task.builder()
                .project(project)
                .title(title)
                .details(details)
                .createdAt(clock.instant())
                .status(resolvedStatus)
                .priority(resolvedPriority)
                .done(resolvedStatus.isDone())
                .taskNumber(taskNumber)
                .dueDate(dueDate)
                .assignee(resolveAssignee(projectId, assigneeId))
                .build());
        eventPublisher.publishEvent(new AuditEvent(
                "TASK_CREATED", "TASK", saved.getId(), userId, taskChanges(saved)));
        return saved;
    }

    /**
     * Replaces a task's mutable fields after checking its optimistic-lock version and publishes
     * a {@code TASK_UPDATED} event (including {@code previousAssigneeId} for assignment notifications).
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @taskSecurity.canModify(#id)")
    public Task update(UUID id, UpdateTaskRequest r) {
        Task task = read(id);
        if (r.version() == null || !Objects.equals(task.getVersion(), r.version())) {
            throw new TaskConflictException(id, r.version(), task.getVersion());
        }
        UUID previousAssigneeId = task.getAssignee() != null ? task.getAssignee().getId() : null;
        TaskStatus resolvedStatus = resolveUpdatedStatus(task.getStatus(), r.status(), r.done());
        task.setTitle(r.title());
        task.setDetails(r.details());
        task.setStatus(resolvedStatus);
        task.setDone(resolvedStatus.isDone());
        if (r.priority() != null) {
            task.setPriority(r.priority());
        }
        task.setDueDate(r.dueDate());
        task.setAssignee(resolveAssignee(task.getProject().getId(), r.assigneeId()));
        Task saved = taskRepository.saveAndFlush(task);
        Map<String, Object> changes = taskChanges(saved);
        if (previousAssigneeId != null) {
            changes.put("previousAssigneeId", previousAssigneeId.toString());
        }
        eventPublisher.publishEvent(new AuditEvent(
                "TASK_UPDATED", "TASK", saved.getId(), securityContext.getCurrentUserId(), changes));
        return saved;
    }

    /**
     * Updates a task's workflow status (and optional priority) at the expected optimistic-lock
     * version, keeping {@code done} synchronized with {@code status == DONE}.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @taskSecurity.canModify(#id)")
    public Task updateStatus(UUID id, UpdateTaskStatusRequest r) {
        Task task = read(id);
        if (r.version() == null || !Objects.equals(task.getVersion(), r.version())) {
            throw new TaskConflictException(id, r.version(), task.getVersion());
        }
        task.setStatus(r.status());
        task.setDone(r.status().isDone());
        if (r.priority() != null) {
            task.setPriority(r.priority());
        }
        Task saved = taskRepository.saveAndFlush(task);
        eventPublisher.publishEvent(new AuditEvent(
                "TASK_STATUS_CHANGED", "TASK", saved.getId(), securityContext.getCurrentUserId(), taskChanges(saved)));
        return saved;
    }

    private static TaskStatus resolveUpdatedStatus(TaskStatus currentStatus, TaskStatus requestedStatus,
                                                   Boolean requestedDone) {
        if (requestedStatus != null) {
            return requestedStatus;
        }
        if (Boolean.TRUE.equals(requestedDone)) {
            return TaskStatus.DONE;
        }
        if (currentStatus == null || currentStatus == TaskStatus.DONE) {
            return TaskStatus.TODO;
        }
        return currentStatus;
    }

    /**
     * Resolves an optional task assignee: returns {@code null} when unassigned, or validates that
     * the specified user is a member of the project.
     */
    private User resolveAssignee(UUID projectId, UUID assigneeId) {
        if (assigneeId == null) {
            return null;
        }
        if (!projectSecurity.isMember(projectId, assigneeId)) {
            throw new InvalidAssigneeException(assigneeId, projectId);
        }
        return userRepository.getReferenceById(assigneeId);
    }

    /**
     * Toggles a task's completion status at the expected optimistic-lock version and publishes
     * a {@code TASK_STATUS_CHANGED} event.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @taskSecurity.canModify(#id)")
    public Task setDone(UUID id, boolean done, long expectedVersion) {
        Task task = read(id);
        if (!Objects.equals(task.getVersion(), expectedVersion)) {
            throw new TaskConflictException(id, expectedVersion, task.getVersion());
        }
        TaskStatus nextStatus = resolveUpdatedStatus(task.getStatus(), null, done);
        task.setStatus(nextStatus);
        task.setDone(nextStatus.isDone());
        Task saved = taskRepository.saveAndFlush(task);
        eventPublisher.publishEvent(new AuditEvent(
                "TASK_STATUS_CHANGED", "TASK", saved.getId(), securityContext.getCurrentUserId(), taskChanges(saved)));
        return saved;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @taskSecurity.canModify(#id)")
    public Task setDone(UUID id, UUID projectId, boolean done, long expectedVersion) {
        return setDone(id, done, expectedVersion);
    }

    /**
     * Deletes a task at the expected optimistic-lock version and publishes a {@code TASK_DELETED} event.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @taskSecurity.isProjectManager(#id)")
    public void delete(UUID id, long version) {
        Task task = read(id);
        if (!Objects.equals(task.getVersion(), version)) {
            throw new TaskConflictException(id, version, task.getVersion());
        }
        Map<String, Object> changes = taskChanges(task);
        taskRepository.delete(task);
        eventPublisher.publishEvent(new AuditEvent(
                "TASK_DELETED", "TASK", id, securityContext.getCurrentUserId(), changes));
    }

    /**
     * Builds a snapshot map of a task's key properties for audit logging and event listeners.
     */
    private Map<String, Object> taskChanges(Task task) {
        Map<String, Object> changes = new LinkedHashMap<>();
        if (task.getProject() != null && task.getProject().getId() != null) {
            changes.put("projectId", task.getProject().getId().toString());
        }
        changes.put("title", task.getTitle());
        changes.put("done", task.isDone());
        if (task.getStatus() != null) {
            changes.put("status", task.getStatus().name());
        }
        if (task.getPriority() != null) {
            changes.put("priority", task.getPriority().name());
        }
        String taskKey = task.getTaskKey();
        if (taskKey != null) {
            changes.put("taskKey", taskKey);
        }
        if (task.getDueDate() != null) {
            changes.put("dueDate", task.getDueDate().toString());
        }
        if (task.getAssignee() != null && task.getAssignee().getId() != null) {
            changes.put("assigneeId", task.getAssignee().getId().toString());
        }
        return changes;
    }

    /**
     * Internal helper that fetches a task scoped to projects the current user belongs to,
     * throwing {@link TaskNotFoundException} (404) if missing or inaccessible.
     */
    private Task read(UUID id) {
        UUID userId = securityContext.getCurrentUserId();
        return taskRepository.findByIdAndUserId(id, userId).orElseThrow(() -> new TaskNotFoundException(id));
    }

    /**
     * Searches all tasks visible to the current user matching optional title and completion filters.
     */
    public List<Task> search(String title, Boolean done) {
        UUID userId = securityContext.getCurrentUserId();
        return taskRepository.search(userId, title, done);
    }

    /**
     * Searches a single page of tasks visible to the current user matching optional title and completion filters.
     */
    @Transactional(readOnly = true)
    public Page<Task> search(String title, Boolean done, Pageable pageable) {
        return search(title, done, null, null, null, pageable);
    }

    /**
     * Searches a single page of tasks visible to the current user matching optional filters.
     */
    @Transactional(readOnly = true)
    public Page<Task> search(String title, Boolean done, UUID projectId,
                             TaskStatus status, TaskPriority priority, Pageable pageable) {
        return search(title, done, projectId, null, status, priority, null, pageable);
    }

    /**
     * Searches a single page of tasks visible to the current user with optional assignee and
     * hybrid full-text / trigram / task-key query filters.
     */
    @Transactional(readOnly = true)
    public Page<Task> search(String title, Boolean done, UUID projectId, UUID assigneeId,
                             TaskStatus status, TaskPriority priority, String q, Pageable pageable) {
        UUID userId = securityContext.getCurrentUserId();
        SearchQueryParser.ParsedSearchQuery parsed = SearchQueryParser.parse(q);
        if (parsed == null) {
            return taskRepository.search(userId, title, done, projectId, assigneeId, status, priority, null, pageable);
        }
        if (parsed.typoEligible()) {
            taskRepository.setTrgmWordSimilarityThreshold(trgmWordThreshold);
        }
        // Strip JPA Sort properties because hybrid ordering is computed by relevance in native SQL.
        Pageable unsortedPage = pageable.isPaged()
                ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize())
                : Pageable.unpaged();
        Page<UUID> idPage = taskRepository.searchHybridIds(
                userId,
                title,
                done,
                projectId,
                assigneeId,
                status != null ? status.name() : null,
                priority != null ? priority.name() : null,
                parsed.lower(),
                parsed.likePattern(),
                parsed.prefixLikePattern(),
                parsed.exactKeyPrefix(),
                parsed.exactKeyNumber(),
                parsed.tsQuery(),
                parsed.typoEligible(),
                unsortedPage
        );
        if (idPage.isEmpty()) {
            return Page.empty(pageable);
        }
        List<Task> fetched = taskRepository.findAllByIdInWithProjectAndAssignee(idPage.getContent());
        Map<UUID, Task> byId = new HashMap<>(fetched.size());
        for (Task task : fetched) {
            byId.put(task.getId(), task);
        }
        List<Task> ordered = new ArrayList<>(idPage.getContent().size());
        for (UUID id : idPage.getContent()) {
            Task task = byId.get(id);
            if (task != null) {
                ordered.add(task);
            }
        }
        return new PageImpl<>(ordered, pageable, idPage.getTotalElements());
    }

    /**
     * Returns lightweight workspace task counters for sidebar badges and profile stats without
     * transferring full task lists on login.
     */
    @Transactional(readOnly = true)
    public TaskSummaryResponse summarize() {
        UUID userId = securityContext.getCurrentUserId();
        List<Object[]> rows = taskRepository.summarizeForUser(userId);
        if (rows == null || rows.isEmpty()) {
            return new TaskSummaryResponse(0, 0, 0);
        }
        Object[] row = rows.getFirst();
        return new TaskSummaryResponse(
                row[0] != null ? ((Number) row[0]).longValue() : 0L,
                row[1] != null ? ((Number) row[1]).longValue() : 0L,
                row[2] != null ? ((Number) row[2]).longValue() : 0L
        );
    }
}
