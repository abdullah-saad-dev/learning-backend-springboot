package com.example.demo.project;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.ReadCacheTtlProperties;
import com.example.demo.cache.port.ReadCache;
import com.example.demo.project.exceptions.ProjectNotFoundException;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component("projectSecurity")
public class ProjectSecurity {
    private final ProjectRepository projectRepository;
    private final AppSecurityContext securityContext;
    private final ReadCache readCache;
    private final ReadCacheTtlProperties cacheTtlProperties;

    public ProjectSecurity(ProjectRepository projectRepository,
                           AppSecurityContext securityContext,
                           ReadCache readCache,
                           ReadCacheTtlProperties cacheTtlProperties) {
        this.projectRepository = projectRepository;
        this.securityContext = securityContext;
        this.readCache = readCache;
        this.cacheTtlProperties = cacheTtlProperties;
    }

    public static String roleCacheKey(UUID projectId, UUID userId) {
        return projectId + ":" + userId;
    }

    /**
     * Resolves a user's role in a project using a single cached {@code project-role} lookup
     * ({@code MANAGER}, {@code MEMBER}, or {@code NONE}), falling back to PostgreSQL on miss
     * or cache outage.
     */
    public CachedProjectRole resolveRole(UUID projectId, UUID userId) {
        if (projectId == null || userId == null) {
            return CachedProjectRole.NONE;
        }
        String key = roleCacheKey(projectId, userId);
        return readCache.get(CacheNamespaces.PROJECT_ROLE, key, CachedProjectRole.class)
                .orElseGet(() -> {
                    CachedProjectRole role = projectRepository.findRoleName(projectId, userId)
                            .map(CachedProjectRole::valueOf)
                            .orElse(CachedProjectRole.NONE);
                    readCache.put(CacheNamespaces.PROJECT_ROLE, key, role, cacheTtlProperties.projectRole());
                    return role;
                });
    }

    /**
     * Checks whether the current user is a {@code MANAGER} of the specified project.
     * Throws {@link ProjectNotFoundException} (404) if the user is not a member of the project at all,
     * preventing cross-tenant project existence enumeration.
     */
    public boolean isManager(UUID projectId) {
        if (projectId == null) {
            throw new ProjectNotFoundException("no project with id null");
        }
        UUID currentUserId = securityContext.getCurrentUserId();
        CachedProjectRole role = resolveRole(projectId, currentUserId);
        if (role == CachedProjectRole.NONE) {
            throw new ProjectNotFoundException("no project with id " + projectId);
        }
        return role == CachedProjectRole.MANAGER;
    }

    /**
     * Checks whether the specified user is a {@code MANAGER} of the project.
     */
    public boolean isManager(UUID projectId, UUID userId) {
        return resolveRole(projectId, userId) == CachedProjectRole.MANAGER;
    }

    /**
     * Checks whether the current user belongs to the specified project in any role.
     */
    public boolean isMember(UUID projectId) {
        return isMember(projectId, securityContext.getCurrentUserId());
    }

    /**
     * Checks whether the specified user belongs to the project in any role.
     */
    public boolean isMember(UUID projectId, UUID userId) {
        return resolveRole(projectId, userId) != CachedProjectRole.NONE;
    }
}
