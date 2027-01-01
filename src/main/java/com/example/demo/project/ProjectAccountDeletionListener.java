package com.example.demo.project;

import com.example.demo.auth.events.UserAccountDeletingEvent;
import com.example.demo.auth.exceptions.AccountDeletionConflictException;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.TransactionAwareCacheEvictor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Enforces project-ownership invariants and cleans up solo projects when a user
 * permanently deletes their account. Runs synchronously inside the deletion transaction
 * so throwing {@link AccountDeletionConflictException} aborts and rolls back cleanly.
 */
@Slf4j
@Component
public class ProjectAccountDeletionListener {

    private final ProjectRepository projectRepository;
    private final TransactionAwareCacheEvictor cacheEvictor;

    public ProjectAccountDeletionListener(ProjectRepository projectRepository,
                                          TransactionAwareCacheEvictor cacheEvictor) {
        this.projectRepository = projectRepository;
        this.cacheEvictor = cacheEvictor;
    }

    @EventListener
    public void onUserAccountDeleting(UserAccountDeletingEvent event) {
        List<String> blockingProjects = projectRepository.findSharedSoleManagerProjectNames(event.userId());
        if (!blockingProjects.isEmpty()) {
            throw new AccountDeletionConflictException(
                    "Cannot delete account while you are the sole manager of shared project(s): "
                            + String.join(", ", blockingProjects)
                            + ". Promote another manager or delete those projects first.");
        }

        List<UUID> projectIds = projectRepository.findProjectIdsByUserId(event.userId());
        int deletedSolo = projectRepository.deleteSoloProjectsForUser(event.userId());
        if (!projectIds.isEmpty()) {
            cacheEvictor.evictAllAfterCommit(
                    CacheNamespaces.PROJECT_ROLE,
                    projectIds.stream().map(pid -> ProjectSecurity.roleCacheKey(pid, event.userId())).toList()
            );
            cacheEvictor.evictAllAfterCommit(
                    CacheNamespaces.PROJECT_MEMBERS,
                    projectIds.stream().map(UUID::toString).toList()
            );
        }
        if (deletedSolo > 0) {
            log.atInfo()
                    .setMessage("deleted solo projects for removed user account")
                    .addKeyValue("userId", event.userId())
                    .addKeyValue("deletedProjects", deletedSolo)
                    .log();
        }
    }
}
