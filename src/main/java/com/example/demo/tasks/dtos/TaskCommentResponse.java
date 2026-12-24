package com.example.demo.tasks.dtos;

import com.example.demo.auth.entity.User;
import com.example.demo.tasks.entity.TaskComment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TaskCommentResponse(
        UUID id,
        UUID taskId,
        UUID authorId,
        String authorUsername,
        String authorAvatarUrl,
        String body,
        Instant createdAt,
        Instant updatedAt
) {
    public static TaskCommentResponse of(TaskComment comment) {
        User author = comment.getAuthor();
        return new TaskCommentResponse(
                comment.getId(),
                comment.getTask() != null ? comment.getTask().getId() : null,
                author != null ? author.getId() : null,
                author != null ? author.getUsername() : null,
                author != null ? author.getAvatarUrl() : null,
                comment.getBody(),
                comment.getCreatedAt(),
                comment.getUpdatedAt()
        );
    }

    public static List<TaskCommentResponse> of(List<TaskComment> comments) {
        return comments.stream().map(TaskCommentResponse::of).toList();
    }
}
