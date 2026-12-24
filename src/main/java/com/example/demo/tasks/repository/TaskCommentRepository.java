package com.example.demo.tasks.repository;

import com.example.demo.tasks.entity.TaskComment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TaskCommentRepository extends JpaRepository<TaskComment, UUID> {

    @Query(
        value = """
            select c from TaskComment c
            left join fetch c.author
            where c.task.id = :taskId
            order by c.createdAt desc, c.id desc
        """,
        countQuery = """
            select count(c) from TaskComment c
            where c.task.id = :taskId
        """
    )
    Page<TaskComment> findPageByTaskIdWithAuthor(@Param("taskId") UUID taskId, Pageable pageable);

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
