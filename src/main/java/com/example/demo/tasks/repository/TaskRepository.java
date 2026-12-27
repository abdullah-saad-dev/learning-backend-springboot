package com.example.demo.tasks.repository;

import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;


@Repository
public interface TaskRepository extends JpaRepository<Task, UUID> {
    // hibernate infers the type directly from the column but not from functions output
    @Query(
            value = """
            select t from Task as t
                join fetch t.project as p
                left join fetch t.assignee
                join p.membersWithRole as pu
                where key(pu).id = :userId
                and (cast(:title as String) is null or upper(t.title) = upper(cast(:title as String)))
                and (:done is null or t.done = :done)
                and (:projectId is null or p.id = :projectId)
                and (:assigneeId is null or t.assignee.id = :assigneeId)
                and (:status is null or t.status = :status)
                and (:priority is null or t.priority = :priority)
                and (cast(:qPattern as String) is null
                     or lower(t.title) like cast(:qPattern as String)
                     or concat(lower(p.keyPrefix), '-', cast(t.taskNumber as string)) like cast(:qPattern as String))
            """,
            countQuery = """
            select count(t) from Task as t
                join t.project as p
                join p.membersWithRole as pu
                where key(pu).id = :userId
                and (cast(:title as String) is null or upper(t.title) = upper(cast(:title as String)))
                and (:done is null or t.done = :done)
                and (:projectId is null or p.id = :projectId)
                and (:assigneeId is null or t.assignee.id = :assigneeId)
                and (:status is null or t.status = :status)
                and (:priority is null or t.priority = :priority)
                and (cast(:qPattern as String) is null
                     or lower(t.title) like cast(:qPattern as String)
                     or concat(lower(p.keyPrefix), '-', cast(t.taskNumber as string)) like cast(:qPattern as String))
            """
    )
    Page<Task> search(@Param("userId") UUID userId,
                      @Param("title") String title,
                      @Param("done") Boolean done,
                      @Param("projectId") UUID projectId,
                      @Param("assigneeId") UUID assigneeId,
                      @Param("status") TaskStatus status,
                      @Param("priority") TaskPriority priority,
                      @Param("qPattern") String qPattern,
                      Pageable pageable);

    default Page<Task> search(UUID userId,
                              String title,
                              Boolean done,
                              UUID projectId,
                              TaskStatus status,
                              TaskPriority priority,
                              Pageable pageable) {
        return search(userId, title, done, projectId, null, status, priority, null, pageable);
    }

    default Page<Task> search(UUID userId, String title, Boolean done, Pageable pageable) {
        return search(userId, title, done, null, null, null, null, null, pageable);
    }

    default List<Task> search(UUID userId, String title, Boolean done) {
        return search(userId, title, done, null, null, null, null, null,
                Pageable.unpaged(Sort.by(Sort.Direction.DESC, "createdAt"))).getContent();
    }

    @Query(value = "SELECT set_config('pg_trgm.word_similarity_threshold', CAST(:threshold AS text), true)",
            nativeQuery = true)
    String setTrgmWordSimilarityThreshold(@Param("threshold") double threshold);

    @Query(
            value = """
                SELECT t.id
                FROM tasks t
                INNER JOIN projects p ON p.id = t.project_id
                INNER JOIN projects_users pu ON pu.project_id = t.project_id AND pu.user_id = :userId
                WHERE (CAST(:title AS text) IS NULL OR upper(t.title) = upper(CAST(:title AS text)))
                  AND (CAST(:done AS boolean) IS NULL OR t.done = CAST(:done AS boolean))
                  AND (CAST(:projectId AS uuid) IS NULL OR t.project_id = CAST(:projectId AS uuid))
                  AND (CAST(:assigneeId AS uuid) IS NULL OR t.assignee_id = CAST(:assigneeId AS uuid))
                  AND (CAST(:status AS text) IS NULL OR t.status = CAST(:status AS text))
                  AND (CAST(:priority AS text) IS NULL OR t.priority = CAST(:priority AS text))
                  AND (
                      (CAST(:exactKeyPrefix AS text) IS NOT NULL
                          AND lower(p.key_prefix) = CAST(:exactKeyPrefix AS text)
                          AND t.task_number = CAST(:exactKeyNumber AS integer))
                      OR (t.task_number > 0
                          AND (lower(p.key_prefix) || '-' || CAST(t.task_number AS text)) LIKE :likePattern ESCAPE '\\')
                      OR (CAST(:tsQuery AS text) IS NOT NULL
                          AND t.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text)))
                      OR lower(t.title) LIKE :likePattern ESCAPE '\\'
                      OR (t.details IS NOT NULL AND lower(t.details) LIKE :likePattern ESCAPE '\\')
                      OR (:typoEligible = true AND (
                          CAST(:qLower AS text) <% lower(t.title)
                          OR (t.details IS NOT NULL AND CAST(:qLower AS text) <% lower(t.details))
                      ))
                  )
                ORDER BY (
                    CASE WHEN CAST(:exactKeyPrefix AS text) IS NOT NULL
                              AND lower(p.key_prefix) = CAST(:exactKeyPrefix AS text)
                              AND t.task_number = CAST(:exactKeyNumber AS integer)
                         THEN 100.0 ELSE 0.0 END
                    + CASE WHEN t.task_number > 0
                                AND (lower(p.key_prefix) || '-' || CAST(t.task_number AS text)) LIKE :prefixLikePattern ESCAPE '\\'
                           THEN 50.0 ELSE 0.0 END
                    + CASE WHEN lower(t.title) = CAST(:qLower AS text) THEN 40.0
                           WHEN lower(t.title) LIKE :prefixLikePattern ESCAPE '\\' THEN 20.0
                           WHEN lower(t.title) LIKE :likePattern ESCAPE '\\' THEN 10.0
                           ELSE 0.0 END
                    + CASE WHEN CAST(:tsQuery AS text) IS NOT NULL
                                AND t.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text))
                           THEN ts_rank_cd(t.search_vector, to_tsquery('english', CAST(:tsQuery AS text))) * 15.0
                           ELSE 0.0 END
                    + CASE WHEN :typoEligible = true
                           THEN GREATEST(
                               word_similarity(CAST(:qLower AS text), lower(t.title)) * 8.0,
                               CASE WHEN t.details IS NOT NULL
                                    THEN word_similarity(CAST(:qLower AS text), lower(t.details)) * 4.0
                                    ELSE 0.0 END
                           )
                           ELSE 0.0 END
                ) DESC,
                t.created_at DESC,
                t.id DESC
            """,
            countQuery = """
                SELECT COUNT(t.id)
                FROM tasks t
                INNER JOIN projects p ON p.id = t.project_id
                INNER JOIN projects_users pu ON pu.project_id = t.project_id AND pu.user_id = :userId
                WHERE (CAST(:title AS text) IS NULL OR upper(t.title) = upper(CAST(:title AS text)))
                  AND (CAST(:done AS boolean) IS NULL OR t.done = CAST(:done AS boolean))
                  AND (CAST(:projectId AS uuid) IS NULL OR t.project_id = CAST(:projectId AS uuid))
                  AND (CAST(:assigneeId AS uuid) IS NULL OR t.assignee_id = CAST(:assigneeId AS uuid))
                  AND (CAST(:status AS text) IS NULL OR t.status = CAST(:status AS text))
                  AND (CAST(:priority AS text) IS NULL OR t.priority = CAST(:priority AS text))
                  AND (
                      (CAST(:exactKeyPrefix AS text) IS NOT NULL
                          AND lower(p.key_prefix) = CAST(:exactKeyPrefix AS text)
                          AND t.task_number = CAST(:exactKeyNumber AS integer))
                      OR (t.task_number > 0
                          AND (lower(p.key_prefix) || '-' || CAST(t.task_number AS text)) LIKE :likePattern ESCAPE '\\')
                      OR (CAST(:tsQuery AS text) IS NOT NULL
                          AND t.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text)))
                      OR lower(t.title) LIKE :likePattern ESCAPE '\\'
                      OR (t.details IS NOT NULL AND lower(t.details) LIKE :likePattern ESCAPE '\\')
                      OR (:typoEligible = true AND (
                          CAST(:qLower AS text) <% lower(t.title)
                          OR (t.details IS NOT NULL AND CAST(:qLower AS text) <% lower(t.details))
                      ))
                  )
            """,
            nativeQuery = true
    )
    Page<UUID> searchHybridIds(@Param("userId") UUID userId,
                               @Param("title") String title,
                               @Param("done") Boolean done,
                               @Param("projectId") UUID projectId,
                               @Param("assigneeId") UUID assigneeId,
                               @Param("status") String status,
                               @Param("priority") String priority,
                               @Param("qLower") String qLower,
                               @Param("likePattern") String likePattern,
                               @Param("prefixLikePattern") String prefixLikePattern,
                               @Param("exactKeyPrefix") String exactKeyPrefix,
                               @Param("exactKeyNumber") Integer exactKeyNumber,
                               @Param("tsQuery") String tsQuery,
                               @Param("typoEligible") boolean typoEligible,
                               Pageable pageable);

    @Query("""
        select t from Task t
        join fetch t.project
        left join fetch t.assignee
        where t.id in (:ids)
    """)
    List<Task> findAllByIdInWithProjectAndAssignee(@Param("ids") Collection<UUID> ids);

    @Query(value = """
        SELECT
            COUNT(*) FILTER (WHERE t.assignee_id = :userId AND t.status NOT IN ('DONE', 'CANCELLED')) AS open_mine,
            COUNT(*) FILTER (WHERE t.assignee_id = :userId AND t.status IN ('DONE', 'CANCELLED')) AS done_mine,
            COUNT(*) FILTER (WHERE t.status NOT IN ('DONE', 'CANCELLED')) AS open_all
        FROM tasks t
        INNER JOIN projects_users pu ON pu.project_id = t.project_id AND pu.user_id = :userId
    """, nativeQuery = true)
    List<Object[]> summarizeForUser(@Param("userId") UUID userId);

    // Backed by idx_tasks_assignee_id (V12).
    @Query("""
    select t from Task t
        where t.assignee.id = :userId and t.project.id = :projectId
        order by t.createdAt desc
    """)
    List<Task> findAssignedToUserInProject(@Param("userId") UUID userId, @Param("projectId") UUID projectId);

    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM Task t WHERE t.id = :id AND t.version = :version")
    int deleteById(UUID id, long version);

    @Modifying
    @Query("UPDATE Task t SET t.assignee = null WHERE t.project.id = :projectId AND t.assignee.id = :userId")
    int unassignUserFromProject(@Param("projectId") UUID projectId, @Param("userId") UUID userId);

    @Query("""
        select case when count(t) > 0 then true else false end
        from Task t
        where t.id = :taskId and t.assignee.id = :userId
    """)
    boolean isUserAssignedToTask(@Param("taskId") UUID taskId, @Param("userId") UUID userId);

    @Query("""
    SELECT t FROM Task t
    JOIN FETCH t.project p
    LEFT JOIN FETCH t.assignee
    JOIN p.membersWithRole m
    WHERE t.id = :taskId
        AND KEY(m).id = :userId
    """)
    Optional<Task> findByIdAndUserId(@Param("taskId") UUID taskId, @Param("userId") UUID userId);

    @Query("""
        select case when count(t) > 0 then true else false end
        from Task t
        join t.project p
        join p.membersWithRole m
        where t.id = :taskId
          and key(m).id = :userId
          and value(m) = com.example.demo.project.enums.ProjectRole.MANAGER
    """)
    boolean isProjectManagerForTask(@Param("taskId") UUID taskId, @Param("userId") UUID userId);

}
