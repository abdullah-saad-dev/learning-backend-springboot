package com.example.demo.tasks.repository;

import com.example.demo.tasks.entity.TaskComment;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskCommentRepository extends JpaRepository<TaskComment, UUID> {

    @Query("""
        select c from TaskComment c
        left join fetch c.author
        where c.task.id = :taskId
        order by c.createdAt desc, c.id desc
    """)
    List<TaskComment> findLatestByTaskIdWithAuthor(@Param("taskId") UUID taskId, Pageable pageable);

    @Query("""
        select c from TaskComment c
        left join fetch c.author
        where c.task.id = :taskId
          and (c.createdAt < :cursorCreatedAt
               or (c.createdAt = :cursorCreatedAt and c.id < :cursorId))
        order by c.createdAt desc, c.id desc
    """)
    List<TaskComment> findOlderByTaskIdWithAuthor(@Param("taskId") UUID taskId,
                                                  @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                                  @Param("cursorId") UUID cursorId,
                                                  Pageable pageable);

    @Query("""
        select c from TaskComment c
        left join fetch c.author
        join fetch c.task t
        join fetch t.project
        where c.id = :commentId
          and t.id = :taskId
    """)
    Optional<TaskComment> findByIdAndTaskIdWithAuthor(@Param("commentId") UUID commentId,
                                                      @Param("taskId") UUID taskId);

    @Query(value = "SELECT set_config('pg_trgm.word_similarity_threshold', CAST(:threshold AS text), true)",
            nativeQuery = true)
    String setTrgmWordSimilarityThreshold(@Param("threshold") double threshold);

    @Query("""
        select c from TaskComment c
        left join fetch c.author
        where c.id in (:ids)
    """)
    List<TaskComment> findAllByIdInWithAuthor(@Param("ids") Collection<UUID> ids);

    @Query(value = """
        SELECT c.id
        FROM task_comments c
        WHERE c.task_id = :taskId
          AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL
               OR c.created_at < CAST(:cursorCreatedAt AS timestamptz)
               OR (c.created_at = CAST(:cursorCreatedAt AS timestamptz)
                   AND c.id < CAST(:cursorId AS uuid)))
          AND (
              (CAST(:tsQuery AS text) IS NOT NULL
                  AND c.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text)))
              OR lower(c.body) LIKE :likePattern ESCAPE '\\'
              OR (:typoEligible = true AND CAST(:qLower AS text) <% lower(c.body))
          )
        ORDER BY c.created_at DESC, c.id DESC
        LIMIT :limit
    """, nativeQuery = true)
    List<UUID> searchInTaskIds(@Param("taskId") UUID taskId,
                               @Param("cursorCreatedAt") Instant cursorCreatedAt,
                               @Param("cursorId") UUID cursorId,
                               @Param("qLower") String qLower,
                               @Param("likePattern") String likePattern,
                               @Param("tsQuery") String tsQuery,
                               @Param("typoEligible") boolean typoEligible,
                               @Param("limit") int limit);

    @Query(value = """
        SELECT c.id,
               t.id AS task_id,
               t.project_id,
               CASE WHEN t.task_number > 0
                    THEN p.key_prefix || '-' || CAST(t.task_number AS text)
                    ELSE NULL END AS task_key,
               t.title AS task_title,
               c.author_id,
               u.username AS author_username,
               CASE
                   WHEN CAST(:tsQuery AS text) IS NOT NULL
                        AND c.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text))
                   THEN ts_headline(
                       'english',
                       regexp_replace(c.body, '[' || chr(57344) || chr(57345) || ']', '', 'g'),
                       to_tsquery('english', CAST(:tsQuery AS text)),
                       'StartSel=' || chr(57344) || ', StopSel=' || chr(57345) || ', MaxFragments=1, MaxWords=22, MinWords=8'
                   )
                   ELSE LEFT(regexp_replace(c.body, '[' || chr(57344) || chr(57345) || ']', '', 'g'), 180)
               END AS snippet,
               c.created_at
        FROM task_comments c
        INNER JOIN tasks t ON t.id = c.task_id
        INNER JOIN projects p ON p.id = t.project_id
        INNER JOIN projects_users pu ON pu.project_id = t.project_id AND pu.user_id = :userId
        LEFT JOIN users u ON u.id = c.author_id
        WHERE (CAST(:projectId AS uuid) IS NULL OR t.project_id = CAST(:projectId AS uuid))
          AND (
              (CAST(:tsQuery AS text) IS NOT NULL
                  AND c.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text)))
              OR lower(c.body) LIKE :likePattern ESCAPE '\\'
              OR (:typoEligible = true AND CAST(:qLower AS text) <% lower(c.body))
          )
        ORDER BY (
            CASE WHEN CAST(:tsQuery AS text) IS NOT NULL
                      AND c.search_vector @@ to_tsquery('english', CAST(:tsQuery AS text))
                 THEN ts_rank_cd(c.search_vector, to_tsquery('english', CAST(:tsQuery AS text))) * 15.0
                 ELSE 0.0 END
            + CASE WHEN lower(c.body) LIKE :likePattern ESCAPE '\\' THEN 10.0 ELSE 0.0 END
            + CASE WHEN :typoEligible = true
                   THEN word_similarity(CAST(:qLower AS text), lower(c.body)) * 8.0
                   ELSE 0.0 END
        ) DESC,
        c.created_at DESC,
        c.id DESC
        LIMIT :limit
    """, nativeQuery = true)
    List<Object[]> searchGlobal(@Param("userId") UUID userId,
                                @Param("projectId") UUID projectId,
                                @Param("qLower") String qLower,
                                @Param("likePattern") String likePattern,
                                @Param("tsQuery") String tsQuery,
                                @Param("typoEligible") boolean typoEligible,
                                @Param("limit") int limit);
}
