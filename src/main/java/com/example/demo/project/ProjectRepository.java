package com.example.demo.project;

import com.example.demo.project.dtos.ProjectMemberResponse;
import com.example.demo.project.dtos.ProjectMemberSummary;
import com.example.demo.project.enums.ProjectPriority;
import com.example.demo.project.enums.ProjectStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepository extends JpaRepository<Project, UUID> {
    // Intentionally omits `left join fetch p.membersWithRole` so PostgreSQL handles pagination
    // directly instead of Hibernate paginating the whole table in memory.
    @Query(
            value = """
                select p from Project as p
                where exists (
                    select 1 from Project p2
                    join p2.membersWithRole m
                    where p2.id = p.id
                      and key(m).id = :userId
                )
                and (cast(:namePattern as String) is null or lower(p.name) like cast(:namePattern as String))
                and (:status is null or :status = p.status)
                and (:priority is null or :priority = p.priority)
            """,
            countQuery = """
                select count(p) from Project as p
                where exists (
                    select 1 from Project p2
                    join p2.membersWithRole m
                    where p2.id = p.id
                      and key(m).id = :userId
                )
                and (cast(:namePattern as String) is null or lower(p.name) like cast(:namePattern as String))
                and (:status is null or :status = p.status)
                and (:priority is null or :priority = p.priority)
            """
    )
    Page<Project> search(@Param("namePattern") String namePattern,
                         @Param("userId") UUID userId,
                         @Param("status") ProjectStatus status,
                         @Param("priority") ProjectPriority priority,
                         Pageable pageable);

    @Query(value = """
        SELECT project_id, COUNT(*)
        FROM projects_users
        WHERE project_id IN (:projectIds)
        GROUP BY project_id
    """, nativeQuery = true)
    List<Object[]> countMembersByProjectIds(@Param("projectIds") Collection<UUID> projectIds);

    @Query(value = """
        SELECT project_id, role
        FROM projects_users
        WHERE user_id = :userId
          AND project_id IN (:projectIds)
    """, nativeQuery = true)
    List<Object[]> findUserRolesByProjectIds(@Param("userId") UUID userId,
                                             @Param("projectIds") Collection<UUID> projectIds);

    @Query(value = """
        SELECT project_id,
               COUNT(*) AS total_count,
               COUNT(*) FILTER (WHERE status NOT IN ('DONE', 'CANCELLED')) AS open_count,
               COUNT(*) FILTER (WHERE status IN ('IN_PROGRESS', 'IN_REVIEW')) AS started_count,
               COUNT(*) FILTER (WHERE status IN ('DONE', 'CANCELLED')) AS done_count
        FROM tasks
        WHERE project_id IN (:projectIds)
        GROUP BY project_id
    """, nativeQuery = true)
    List<Object[]> summarizeTasksByProjectIds(@Param("projectIds") Collection<UUID> projectIds);

    @Query("""
                select distinct p from Project as p
                left join fetch p.membersWithRole
                where p.id = :projectId
                  and exists (
                      select 1 from Project p2
                      join p2.membersWithRole m
                      where p2.id = p.id
                        and key(m).id = :userId
                  )
            """)
    Optional<Project> findByIdAndUserId(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Query("""
        select case when count(p) > 0 then true else false end
        from Project p
        join p.membersWithRole m
        where p.id = :projectId
          and key(m).id = :userId
          and value(m) = com.example.demo.project.enums.ProjectRole.MANAGER
    """)
    boolean isManager(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Query("""
        select case when count(p) > 0 then true else false end
        from Project p
        join p.membersWithRole m
        where p.id = :projectId
          and key(m).id = :userId
    """)
    boolean isMember(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Query("""
        select new com.example.demo.project.dtos.ProjectMemberSummary(key(m).id, key(m).username, key(m).email)
        from Project p
        join p.membersWithRole m
        where p.id = :projectId
    """)
    List<ProjectMemberSummary> findMemberSummaries(@Param("projectId") UUID projectId);

    @Query("""
        select key(m).id
        from Project p
        join p.membersWithRole m
        where p.id = :projectId
    """)
    List<UUID> findMemberIds(@Param("projectId") UUID projectId);

    @Query(value = """
        SELECT role
        FROM projects_users
        WHERE project_id = :projectId
          AND user_id = :userId
    """, nativeQuery = true)
    Optional<String> findRoleName(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Query(value = """
        SELECT project_id
        FROM projects_users
        WHERE user_id = :userId
    """, nativeQuery = true)
    List<UUID> findProjectIdsByUserId(@Param("userId") UUID userId);

    @Query("""
        select new com.example.demo.project.dtos.ProjectMemberResponse(
            key(m).id, key(m).username, key(m).email, value(m))
        from Project p
        join p.membersWithRole m
        where p.id = :projectId
    """)
    List<ProjectMemberResponse> findMemberResponses(@Param("projectId") UUID projectId);

    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM Project p WHERE p.id = :projectId AND p.version = :expectedVersion")
    int delete(@Param("projectId") UUID projectId, @Param("expectedVersion") long expectedVersion);

    @Query(value = """
        SELECT p.name
        FROM projects p
        WHERE EXISTS (
            SELECT 1 FROM projects_users pu
            WHERE pu.project_id = p.id
              AND pu.user_id = :userId
              AND pu.role = 'MANAGER'
        )
        AND (SELECT COUNT(*) FROM projects_users pu WHERE pu.project_id = p.id AND pu.role = 'MANAGER') = 1
        AND (SELECT COUNT(*) FROM projects_users pu WHERE pu.project_id = p.id) > 1
        ORDER BY p.name ASC
    """, nativeQuery = true)
    List<String> findSharedSoleManagerProjectNames(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        DELETE FROM projects p
        WHERE EXISTS (
            SELECT 1 FROM projects_users pu
            WHERE pu.project_id = p.id
              AND pu.user_id = :userId
        )
        AND (SELECT COUNT(*) FROM projects_users pu WHERE pu.project_id = p.id) = 1
    """, nativeQuery = true)
    int deleteSoloProjectsForUser(@Param("userId") UUID userId);

    @Query(value = """
        UPDATE projects
           SET next_task_number = next_task_number + 1
         WHERE id = :projectId
     RETURNING next_task_number - 1
    """, nativeQuery = true)
    Integer allocateNextTaskNumber(@Param("projectId") UUID projectId);
}
