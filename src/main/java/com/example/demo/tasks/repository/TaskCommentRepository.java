package com.example.demo.tasks.repository;

import com.example.demo.tasks.entity.TaskComment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskCommentRepository extends JpaRepository<TaskComment, UUID> {

    @Query("""
        select c from TaskComment c
        left join fetch c.author
        where c.task.id = :taskId
        order by c.createdAt asc
    """)
    List<TaskComment> findByTaskIdWithAuthor(@Param("taskId") UUID taskId);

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
}
