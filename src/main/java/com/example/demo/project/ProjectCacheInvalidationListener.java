package com.example.demo.project;

import com.example.demo.auth.events.UserProfileUpdatedEvent;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.TransactionAwareCacheEvictor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Keeps cached {@code project-members} lists fresh when a member updates their username
 * or profile. Runs with {@link EventListener} inside {@code AuthService.updateMe}'s
 * existing transaction to look up affected project IDs using a single DB connection, then
 * defers Redis eviction until {@code afterCommit()} (no {@code REQUIRES_NEW} pool deadlock risk).
 */
@Component
public class ProjectCacheInvalidationListener {

    private final ProjectRepository projectRepository;
    private final TransactionAwareCacheEvictor cacheEvictor;

    public ProjectCacheInvalidationListener(ProjectRepository projectRepository,
                                            TransactionAwareCacheEvictor cacheEvictor) {
        this.projectRepository = projectRepository;
        this.cacheEvictor = cacheEvictor;
    }

    @EventListener
    public void onUserProfileUpdated(UserProfileUpdatedEvent event) {
        if (event == null || event.userId() == null) {
            return;
        }
        List<UUID> projectIds = projectRepository.findProjectIdsByUserId(event.userId());
        if (!projectIds.isEmpty()) {
            cacheEvictor.evictAllAfterCommit(
                    CacheNamespaces.PROJECT_MEMBERS,
                    projectIds.stream().map(UUID::toString).toList()
            );
        }
    }
}
