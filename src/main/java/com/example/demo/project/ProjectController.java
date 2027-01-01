package com.example.demo.project;

import com.example.demo.audit.ActivityPageResponse;
import com.example.demo.audit.AuditLogService;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.project.dtos.*;
import com.example.demo.project.enums.ProjectPriority;
import com.example.demo.project.enums.ProjectStatus;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RequestMapping("api/projects")
@RestController
public class ProjectController {

    private final ProjectService projectService;
    private final AuditLogService auditLogService;
    private final AppSecurityContext securityContext;

    public ProjectController(ProjectService projectService, AuditLogService auditLogService,
                             AppSecurityContext securityContext) {
        this.projectService = projectService;
        this.auditLogService = auditLogService;
        this.securityContext = securityContext;
    }

    @GetMapping
    public Page<ProjectResponse> search(
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "priority", required = false) ProjectPriority priority,
            @RequestParam(name = "status", required = false) ProjectStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return projectService.search(name, status, priority, pageable);
    }

    @GetMapping("/{projectId}")
    public ResponseEntity<ProjectResponse> findById(@PathVariable("projectId") UUID projectId, WebRequest request) {
        UUID currentUserId = securityContext.getCurrentUserId();
        Project project = projectService.findById(projectId);
        ProjectResponse response = ProjectResponse.of(project, currentUserId, projectService.findTaskCounts(projectId));
        String etag = "\"project-" + response.id()
                + "-v" + response.version()
                + "-" + response.role()
                + "-m" + response.memberCount()
                + "-t" + response.totalTaskCount()
                + "-" + response.openTaskCount()
                + "-" + response.startedTaskCount()
                + "-" + response.doneTaskCount() + "\"";
        CacheControl cacheControl = CacheControl.noCache().cachePrivate();
        if (request.checkNotModified(etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .cacheControl(cacheControl)
                    .eTag(etag)
                    .build();
        }
        return ResponseEntity.ok()
                .cacheControl(cacheControl)
                .eTag(etag)
                .body(response);
    }

    @PostMapping
    public ResponseEntity<ProjectResponse> create(@Valid @RequestBody CreateProjectRequest r) {
        UUID currentUserId = securityContext.getCurrentUserId();
        ProjectResponse project = ProjectResponse.of(projectService.create(r), currentUserId);
        return ResponseEntity
                .created(createUri(project.id()))
                .body(project);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") UUID id, @RequestParam(name = "version") Long expectedVersion) {
        projectService.delete(id, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}")
    public ResponseEntity<ProjectResponse> update(@PathVariable("id") UUID id,
                                                  @Valid @RequestBody UpdateProjectRequest r) {
        UUID currentUserId = securityContext.getCurrentUserId();
        UpdateProjectRequest normalized = new UpdateProjectRequest(
                id, r.name(), r.description(), r.priority(), r.status(), r.startDate(), r.dueDate(), r.version(),
                r.keyPrefix());
        Project updated = projectService.update(normalized);
        ProjectResponse response = ProjectResponse.of(updated, currentUserId, projectService.findTaskCounts(id));
        return ResponseEntity.ok().body(response);
    }

    @GetMapping("/{id}/members")
    public List<ProjectMemberResponse> getMembers(@PathVariable("id") UUID id) {
        return projectService.getMembers(id);
    }

    @PostMapping("/{id}/members")
    public ResponseEntity<ProjectMemberResponse> addMember(@PathVariable("id") UUID id,
                                                           @Valid @RequestBody AddProjectMemberRequest r) {
        ProjectMemberResponse member = projectService.addMember(id, r.userId(), r.email(), r.role());
        return ResponseEntity.ok(member);
    }

    @DeleteMapping("/{id}/members/{userId}")
    public ResponseEntity<Void> removeMember(@PathVariable("id") UUID id,
                                             @PathVariable("userId") UUID userId) {
        projectService.removeMember(id, userId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/members/{userId}/role")
    public ResponseEntity<ProjectMemberResponse> updateMemberRole(@PathVariable("id") UUID id,
                                                                  @PathVariable("userId") UUID userId,
                                                                  @Valid @RequestBody UpdateProjectMemberRoleRequest r) {
        ProjectMemberResponse member = projectService.updateMemberRole(id, userId, r.role());
        return ResponseEntity.ok(member);
    }

    @GetMapping("/{id}/activity")
    public ActivityPageResponse getActivity(
            @PathVariable("id") UUID id,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", required = false) Integer size) {
        return auditLogService.getProjectActivity(id, cursor, size);
    }

    private URI createUri(UUID id) {
        return UriComponentsBuilder.fromPath("/api/projects/{id}")
                .buildAndExpand(id)
                .encode()
                .toUri();
    }
}
