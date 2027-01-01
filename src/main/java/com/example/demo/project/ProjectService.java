package com.example.demo.project;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.ReadCacheTtlProperties;
import com.example.demo.cache.TransactionAwareCacheEvictor;
import com.example.demo.cache.port.ReadCache;
import com.example.demo.project.dtos.CreateProjectRequest;
import com.example.demo.project.dtos.ProjectMemberResponse;
import com.example.demo.project.dtos.ProjectResponse;
import com.example.demo.project.dtos.ProjectTaskCounts;
import com.example.demo.project.dtos.UpdateProjectRequest;
import com.example.demo.project.enums.ProjectPriority;
import com.example.demo.project.enums.ProjectRole;
import com.example.demo.project.enums.ProjectStatus;
import com.example.demo.project.exceptions.ProjectConflictException;
import com.example.demo.project.exceptions.ProjectNotFoundException;
import com.example.demo.tasks.repository.TaskRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Service
public class ProjectService {
    private static final Pattern KEY_PREFIX_PATTERN = Pattern.compile("^[A-Z][A-Z0-9]{1,9}$");
    private final ProjectRepository projectRepository;
    private final TaskRepository taskRepository;
    private final Clock clock;
    private final AppSecurityContext securityContext;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ReadCache readCache;
    private final TransactionAwareCacheEvictor cacheEvictor;
    private final ReadCacheTtlProperties cacheTtlProperties;
    private final ProjectSecurity projectSecurity;

    public ProjectService(ProjectRepository projectRepository, TaskRepository taskRepository,
                          Clock clock, AppSecurityContext securityContext, UserRepository userRepository,
                          ApplicationEventPublisher eventPublisher,
                          ReadCache readCache,
                          TransactionAwareCacheEvictor cacheEvictor,
                          ReadCacheTtlProperties cacheTtlProperties,
                          ProjectSecurity projectSecurity) {
        this.projectRepository = projectRepository;
        this.taskRepository = taskRepository;
        this.clock = clock;
        this.securityContext = securityContext;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.readCache = readCache;
        this.cacheEvictor = cacheEvictor;
        this.cacheTtlProperties = cacheTtlProperties;
        this.projectSecurity = projectSecurity;
    }

    /**
     * Loads a project visible to the currently authenticated user, or throws {@link ProjectNotFoundException}.
     */
    @Transactional(readOnly = true)
    public Project findById(UUID id) {
        return read(id);
    }

    /**
     * Searches projects the current user belongs to with case-insensitive partial name matching
     * (backed by {@code pg_trgm}), pagination, and batch-loaded member/role/task counts.
     */
    @Transactional(readOnly = true)
    public Page<ProjectResponse> search(String name, ProjectStatus status, ProjectPriority priority, Pageable pageable) {
        UUID userId = securityContext.getCurrentUserId();
        String namePattern = toLikePattern(name);
        Page<Project> page = projectRepository.search(namePattern, userId, status, priority, pageable);
        if (page.isEmpty()) {
            return page.map(p -> ProjectResponse.of(p, null, 0, ProjectTaskCounts.ZERO));
        }
        List<UUID> projectIds = page.getContent().stream().map(Project::getId).toList();
        Map<UUID, Integer> memberCounts = loadMemberCounts(projectIds);
        Map<UUID, ProjectRole> userRoles = loadUserRoles(userId, projectIds);
        Map<UUID, ProjectTaskCounts> taskCounts = loadTaskCounts(projectIds);
        log.atDebug()
                .addKeyValue("projectIds", projectIds)
                .setMessage("projects page read")
                .log();
        return page.map(p -> ProjectResponse.of(
                p,
                userRoles.get(p.getId()),
                memberCounts.getOrDefault(p.getId(), 0),
                taskCounts.getOrDefault(p.getId(), ProjectTaskCounts.ZERO)
        ));
    }

    @Transactional(readOnly = true)
    public ProjectTaskCounts findTaskCounts(UUID projectId) {
        if (projectId == null) {
            return ProjectTaskCounts.ZERO;
        }
        return loadTaskCounts(List.of(projectId)).getOrDefault(projectId, ProjectTaskCounts.ZERO);
    }

    private Map<UUID, Integer> loadMemberCounts(Collection<UUID> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> result = new HashMap<>();
        for (Object[] row : projectRepository.countMembersByProjectIds(projectIds)) {
            result.put(asUuid(row[0]), ((Number) row[1]).intValue());
        }
        return result;
    }

    private Map<UUID, ProjectRole> loadUserRoles(UUID userId, Collection<UUID> projectIds) {
        if (userId == null || projectIds == null || projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ProjectRole> result = new HashMap<>();
        for (Object[] row : projectRepository.findUserRolesByProjectIds(userId, projectIds)) {
            if (row[1] != null) {
                result.put(asUuid(row[0]), ProjectRole.valueOf(row[1].toString()));
            }
        }
        return result;
    }

    private Map<UUID, ProjectTaskCounts> loadTaskCounts(Collection<UUID> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ProjectTaskCounts> result = new HashMap<>();
        for (Object[] row : projectRepository.summarizeTasksByProjectIds(projectIds)) {
            result.put(asUuid(row[0]), new ProjectTaskCounts(
                    ((Number) row[1]).longValue(),
                    ((Number) row[2]).longValue(),
                    ((Number) row[3]).longValue(),
                    ((Number) row[4]).longValue()
            ));
        }
        return result;
    }

    private static UUID asUuid(Object raw) {
        return raw instanceof UUID u ? u : UUID.fromString(raw.toString());
    }

    private static String toLikePattern(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String escaped = raw.trim().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /**
     * Internal helper that fetches a project scoped to the current user's membership,
     * throwing {@link ProjectNotFoundException} (404) if missing or inaccessible.
     */
    private Project read(UUID id) {
        UUID userId = securityContext.getCurrentUserId();
        Project readProject = projectRepository.findByIdAndUserId(id, userId).orElseThrow(
                () -> {
                    log.atDebug()
                            .addKeyValue("userId", userId)
                            .addKeyValue("projectId", id)
                            .setMessage("user is not a member of the project")
                            .log();
                    return new ProjectNotFoundException("no project with id " + id);
                });
        log.atDebug()
                .addKeyValue("projectId", readProject.getId())
                .setMessage("project read")
                .log();
        return readProject;
    }

    /**
     * Creates a new project with the current user as {@code MANAGER}, validates start/due dates,
     * and publishes a {@code PROJECT_CREATED} event.
     */
    @Transactional
    public Project create(CreateProjectRequest r) {
        User current = userRepository.getReferenceById(securityContext.getCurrentUserId());
        Map<User, ProjectRole> members = new HashMap<>();
        if (r.members() != null && !r.members().isEmpty()) {
            Set<UUID> memberIds = new LinkedHashSet<>();
            for (UUID memberId : r.members().keySet()) {
                if (memberId != null && !memberId.equals(current.getId())) {
                    memberIds.add(memberId);
                }
            }
            if (!memberIds.isEmpty()) {
                for (User user : userRepository.findAllById(memberIds)) {
                    ProjectRole role = r.members().get(user.getId());
                    members.put(user, role != null ? role : ProjectRole.MEMBER);
                }
            }
        }
        members.put(current, ProjectRole.MANAGER);
        LocalDate startDate = r.startDate() != null ? r.startDate() : LocalDate.now(clock);
        LocalDate dueDate = r.dueDate() != null ? r.dueDate() : startDate.plusDays(30);
        if (dueDate.isBefore(startDate)) {
            throw new IllegalArgumentException("Due date cannot be earlier than start date");
        }
        Project project = Project.builder()
                .name(r.name())
                .createdAt(clock.instant())
                .description(r.description())
                .dueDate(dueDate)
                .startDate(startDate)
                .priority(r.priority())
                .status(r.status())
                .keyPrefix(normalizeOrDeriveKeyPrefix(r.keyPrefix(), r.name()))
                .membersWithRole(members)
                .build();
        Project savedProject = projectRepository.save(project);
        List<String> roleKeys = members.keySet().stream()
                .map(User::getId)
                .filter(id -> id != null)
                .map(memberId -> ProjectSecurity.roleCacheKey(savedProject.getId(), memberId))
                .toList();
        cacheEvictor.evictAllAfterCommit(CacheNamespaces.PROJECT_ROLE, roleKeys);
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_MEMBERS, savedProject.getId().toString());
        eventPublisher.publishEvent(new AuditEvent(
                "PROJECT_CREATED", "PROJECT", savedProject.getId(), current.getId(), projectChanges(savedProject)));
        log.atInfo()
                .addKeyValue("projectId", savedProject.getId())
                .addKeyValue("managerId", current.getId())
                .setMessage("project created")
                .log();
        return savedProject;
    }

    /**
     * Deletes a project at the expected optimistic-lock version and publishes a {@code PROJECT_DELETED} event.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#id)")
    public void delete(UUID id, long expectedVersion) {
        List<UUID> memberIds = projectRepository.findMemberIds(id);
        int deletedRows = projectRepository.delete(id, expectedVersion);
        UUID userId = securityContext.getCurrentUserId();
        if (deletedRows == 0) {
            throw new ProjectConflictException("the project changed while viewing, please refresh the page and try again");
        }
        cacheEvictor.evictAllAfterCommit(
                CacheNamespaces.PROJECT_ROLE,
                memberIds.stream().map(memberId -> ProjectSecurity.roleCacheKey(id, memberId)).toList()
        );
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_MEMBERS, id.toString());
        eventPublisher.publishEvent(new AuditEvent(
                "PROJECT_DELETED", "PROJECT", id, userId, Map.of("version", expectedVersion)));
        log.atInfo()
                .addKeyValue("projectId", id)
                .setMessage("project deleted")
                .addKeyValue("userId", userId)
                .log();
    }

    /**
     * Updates a project's attributes after verifying its optimistic-lock version and date ordering.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#r.id())")
    public Project update(UpdateProjectRequest r) {
        UUID userId = securityContext.getCurrentUserId();
        Project project = read(r.id());
        if (r.version() != null && project.getVersion() != r.version()) {
            throw new ProjectConflictException("the project changed while viewing, please refresh the page and try again");
        }
        if (r.name() != null) project.setName(r.name());
        if (r.description() != null) project.setDescription(r.description());
        if (r.dueDate() != null) project.setDueDate(r.dueDate());
        if (r.startDate() != null) project.setStartDate(r.startDate());
        if (r.priority() != null) project.setPriority(r.priority());
        if (r.status() != null) project.setStatus(r.status());
        if (r.keyPrefix() != null && !r.keyPrefix().isBlank()) {
            project.setKeyPrefix(normalizeOrDeriveKeyPrefix(r.keyPrefix(), project.getName()));
        }
        if (project.getDueDate() != null && project.getStartDate() != null
                && project.getDueDate().isBefore(project.getStartDate())) {
            throw new IllegalArgumentException("Due date cannot be earlier than start date");
        }

        Project saved = projectRepository.saveAndFlush(project);
        eventPublisher.publishEvent(new AuditEvent(
                "PROJECT_UPDATED", "PROJECT", saved.getId(), userId, projectChanges(saved)));
        log.atInfo()
                .addKeyValue("projectId", r.id())
                .setMessage("project updated")
                .addKeyValue("userId", userId)
                .log();
        return saved;
    }

    /**
     * Lists all members and their assigned roles for a project visible to the current user.
     */
    @Transactional(readOnly = true)
    public List<ProjectMemberResponse> getMembers(UUID projectId) {
        if (!projectSecurity.isMember(projectId)) {
            throw new ProjectNotFoundException("no project with id " + projectId);
        }
        String cacheKey = projectId.toString();
        return readCache.getList(CacheNamespaces.PROJECT_MEMBERS, cacheKey, ProjectMemberResponse.class)
                .orElseGet(() -> {
                    List<ProjectMemberResponse> members = projectRepository.findMemberResponses(projectId);
                    readCache.put(CacheNamespaces.PROJECT_MEMBERS, cacheKey, members, cacheTtlProperties.projectMembers());
                    return members;
                });
    }

    /**
     * Adds a user to a project by user ID and role, requiring {@code MANAGER} authority.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#projectId)")
    public ProjectMemberResponse addMember(UUID projectId, UUID userId, ProjectRole role) {
        return addMember(projectId, userId, null, role);
    }

    /**
     * Adds a user to a project by either user ID or email address with the specified role,
     * and publishes a {@code MEMBER_ADDED} event.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#projectId)")
    public ProjectMemberResponse addMember(UUID projectId, UUID userId, String email, ProjectRole role) {
        Project project = read(projectId);
        User user;
        if (userId != null) {
            user = userRepository.findById(userId)
                    .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));
        } else if (email != null && !email.isBlank()) {
            user = userRepository.findByEmail(email.trim())
                    .orElseThrow(() -> new IllegalArgumentException("No account found for " + email.trim()));
        } else {
            throw new IllegalArgumentException("Either userId or email is required");
        }
        ProjectRole finalRole = role != null ? role : ProjectRole.MEMBER;
        project.addMember(user, finalRole);
        projectRepository.save(project);
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_ROLE, ProjectSecurity.roleCacheKey(projectId, user.getId()));
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_MEMBERS, projectId.toString());
        eventPublisher.publishEvent(new AuditEvent(
                "MEMBER_ADDED", "PROJECT", projectId, securityContext.getCurrentUserId(),
                Map.of("memberId", user.getId().toString(), "username", user.getUsername(), "role", finalRole.name())));
        return new ProjectMemberResponse(user.getId(), user.getUsername(), user.getEmail(), finalRole);
    }

    /**
     * Removes a member from a project and unassigns their tasks in that project, enforcing
     * the sole-manager invariant so a project never loses its last {@code MANAGER}.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#projectId)")
    public void removeMember(UUID projectId, UUID userId) {
        Project project = read(projectId);
        if (project.isManager(userId)) {
            long managerCount = project.getMembersWithRole().values().stream()
                    .filter(r -> r == ProjectRole.MANAGER)
                    .count();
            if (managerCount <= 1) {
                throw new ProjectConflictException("Cannot remove the only manager of a project");
            }
        }
        taskRepository.unassignUserFromProject(projectId, userId);
        project.removeMember(userId);
        projectRepository.save(project);
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_ROLE, ProjectSecurity.roleCacheKey(projectId, userId));
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_MEMBERS, projectId.toString());
        eventPublisher.publishEvent(new AuditEvent(
                "MEMBER_REMOVED", "PROJECT", projectId, securityContext.getCurrentUserId(),
                Map.of("memberId", userId.toString())));
    }

    /**
     * Updates a project member's role while enforcing the sole-manager invariant,
     * and publishes a {@code MEMBER_ROLE_CHANGED} event.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN') or @projectSecurity.isManager(#projectId)")
    public ProjectMemberResponse updateMemberRole(UUID projectId, UUID userId, ProjectRole role) {
        Project project = read(projectId);
        User user = project.getMembersWithRole().keySet().stream()
                .filter(u -> userId.equals(u.getId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("User is not a member of this project: " + userId));
        if (role == ProjectRole.MEMBER && project.isManager(userId)) {
            long managerCount = project.getMembersWithRole().values().stream()
                    .filter(r -> r == ProjectRole.MANAGER)
                    .count();
            if (managerCount <= 1) {
                throw new ProjectConflictException("Cannot demote the only manager of a project");
            }
        }
        ProjectRole previousRole = project.getMembersWithRole().get(user);
        project.addMember(user, role);
        projectRepository.save(project);
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_ROLE, ProjectSecurity.roleCacheKey(projectId, userId));
        cacheEvictor.evictAfterCommit(CacheNamespaces.PROJECT_MEMBERS, projectId.toString());
        eventPublisher.publishEvent(new AuditEvent(
                "MEMBER_ROLE_CHANGED", "PROJECT", projectId, securityContext.getCurrentUserId(),
                Map.of(
                        "memberId", userId.toString(),
                        "username", user.getUsername(),
                        "role", role.name(),
                        "previousRole", previousRole != null ? previousRole.name() : ""
                )));
        return new ProjectMemberResponse(user.getId(), user.getUsername(), user.getEmail(), role);
    }

    /**
     * Builds a snapshot map of a project's key properties and manager IDs for audit and notification events.
     */
    private Map<String, Object> projectChanges(Project project) {
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("name", project.getName());
        if (project.getKeyPrefix() != null) {
            changes.put("keyPrefix", project.getKeyPrefix());
        }
        if (project.getStatus() != null) {
            changes.put("status", project.getStatus().name());
        }
        if (project.getPriority() != null) {
            changes.put("priority", project.getPriority().name());
        }
        if (project.getMembersWithRole() != null) {
            List<String> managerIds = project.getMembersWithRole().entrySet().stream()
                    .filter(e -> e.getValue() == ProjectRole.MANAGER && e.getKey() != null && e.getKey().getId() != null)
                    .map(e -> e.getKey().getId().toString())
                    .toList();
            changes.put("managerIds", managerIds);
        }
        return changes;
    }

    /**
     * Normalizes and validates an explicitly supplied project key prefix, or derives a clean
     * 2–4 character uppercase prefix from the project name when omitted.
     */
    static String normalizeOrDeriveKeyPrefix(String requested, String projectName) {
        if (requested != null && !requested.isBlank()) {
            String normalized = requested.trim().toUpperCase(Locale.ROOT);
            if (!KEY_PREFIX_PATTERN.matcher(normalized).matches()) {
                throw new IllegalArgumentException(
                        "Project key prefix must be 2-10 uppercase letters or digits starting with a letter");
            }
            return normalized;
        }
        if (projectName == null || projectName.isBlank()) {
            return "PRJ";
        }
        String[] words = projectName.trim().split("[^A-Za-z0-9]+");
        if (words.length >= 2) {
            StringBuilder initials = new StringBuilder();
            for (String word : words) {
                if (!word.isEmpty() && initials.length() < 4) {
                    initials.append(Character.toUpperCase(word.charAt(0)));
                }
            }
            String candidate = initials.toString();
            if (KEY_PREFIX_PATTERN.matcher(candidate).matches()) {
                return candidate;
            }
        }
        String cleaned = projectName.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
        if (cleaned.length() > 4) {
            cleaned = cleaned.substring(0, 4);
        }
        if (KEY_PREFIX_PATTERN.matcher(cleaned).matches()) {
            return cleaned;
        }
        return "PRJ";
    }
}
