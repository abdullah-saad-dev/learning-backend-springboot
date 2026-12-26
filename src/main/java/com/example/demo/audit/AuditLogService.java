package com.example.demo.audit;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.common.CursorCodec;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.exceptions.ProjectNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@Transactional(readOnly = true)
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final ProjectRepository projectRepository;
    private final AppSecurityContext securityContext;
    private final Clock clock;

    @Value("${app.pagination.activity.default-size:20}")
    private int activityDefaultSize = 20;

    @Value("${app.pagination.activity.max-size:50}")
    private int activityMaxSize = 50;

    public AuditLogService(AuditLogRepository auditLogRepository,
                           ProjectRepository projectRepository,
                           AppSecurityContext securityContext,
                           Clock clock) {
        this.auditLogRepository = auditLogRepository;
        this.projectRepository = projectRepository;
        this.securityContext = securityContext;
        this.clock = clock;
    }

    /**
     * Synchronous event listener that records a persistent {@link AuditLog} entry inside
     * the caller's database transaction whenever an {@link AuditEvent} is published.
     */
    @EventListener
    @Transactional
    public void onAuditEvent(AuditEvent event) {
        if (event.actorId() == null || event.entityId() == null) {
            return;
        }
        Map<String, Object> changes = event.changes() != null ? event.changes() : Map.of();
        UUID projectId = resolveProjectId(event, changes);
        AuditLog entry = AuditLog.builder()
                .action(event.action())
                .entityType(event.entityType())
                .entityId(event.entityId())
                .projectId(projectId)
                .actorId(event.actorId())
                .changes(changes)
                .createdAt(clock.instant())
                .build();
        auditLogRepository.save(entry);
        log.atDebug()
                .setMessage("audit log recorded")
                .addKeyValue("action", event.action())
                .addKeyValue("entityType", event.entityType())
                .addKeyValue("entityId", event.entityId())
                .addKeyValue("actorId", event.actorId())
                .log();
    }

    /**
     * Returns cursor-paginated audit log entries for a project (clamped by
     * {@code app.pagination.activity.*}), verifying that the caller is a member first.
     */
    public ActivityPageResponse getProjectActivity(UUID projectId, String cursor, Integer size) {
        UUID userId = securityContext.getCurrentUserId();
        if (!projectRepository.isMember(projectId, userId)) {
            throw new ProjectNotFoundException("no project with id " + projectId);
        }
        CursorCodec.Cursor decoded = CursorCodec.decode(cursor);
        int max = Math.max(activityMaxSize, 1);
        int def = Math.min(Math.max(activityDefaultSize, 1), max);
        int safeSize = size == null ? def : Math.min(Math.max(size, 1), max);

        PageRequest pageable = PageRequest.of(0, safeSize + 1);
        List<AuditLog> fetched = decoded != null
                ? auditLogRepository.findProjectActivityBefore(projectId, decoded.createdAt(), decoded.id(), pageable)
                : auditLogRepository.findProjectActivity(projectId, pageable);

        boolean hasMore = fetched.size() > safeSize;
        List<AuditLog> items = hasMore ? fetched.subList(0, safeSize) : fetched;
        String nextCursor = hasMore && !items.isEmpty()
                ? CursorCodec.encode(items.getLast().getCreatedAt(), items.getLast().getId())
                : null;
        return new ActivityPageResponse(AuditLogResponse.of(items), safeSize, nextCursor, hasMore);
    }

    private static UUID resolveProjectId(AuditEvent event, Map<String, Object> changes) {
        if ("PROJECT".equals(event.entityType())) {
            return event.entityId();
        }
        Object rawProjectId = changes.get("projectId");
        if (rawProjectId == null) {
            return null;
        }
        String text = rawProjectId.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
