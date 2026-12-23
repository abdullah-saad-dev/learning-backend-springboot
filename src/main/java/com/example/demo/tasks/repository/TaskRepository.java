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
                join p.membersWithRole as pu
                where key(pu).id = :userId
                and (cast(:title as String) is null or upper(t.title) = upper(cast(:title as String)))
                and (:done is null or t.done = :done)
                and (:projectId is null or p.id = :projectId)
                and (:status is null or t.status = :status)
                and (:priority is null or t.priority = :priority)
            """,
            countQuery = """
            select count(t) from Task as t
                join t.project as p
                join p.membersWithRole as pu
                where key(pu).id = :userId
                and (cast(:title as String) is null or upper(t.title) = upper(cast(:title as String)))
                and (:done is null or t.done = :done)
                and (:projectId is null or p.id = :projectId)
                and (:status is null or t.status = :status)
                and (:priority is null or t.priority = :priority)
            """
    )
    Page<Task> search(@Param("userId") UUID userId,
                      @Param("title") String title,
                      @Param("done") Boolean done,
                      @Param("projectId") UUID projectId,
                      @Param("status") TaskStatus status,
                      @Param("priority") TaskPriority priority,
                      Pageable pageable);

    default Page<Task> search(UUID userId, String title, Boolean done, Pageable pageable) {
        return search(userId, title, done, null, null, null, pageable);
    }

    default List<Task> search(UUID userId, String title, Boolean done) {
        return search(userId, title, done, null, null, null,
                Pageable.unpaged(Sort.by(Sort.Direction.DESC, "createdAt"))).getContent();
    }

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
