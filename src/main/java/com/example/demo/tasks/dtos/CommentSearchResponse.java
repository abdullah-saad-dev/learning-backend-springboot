package com.example.demo.tasks.dtos;

import java.time.Instant;
import java.util.UUID;

public record CommentSearchResponse(
        UUID commentId,
        UUID taskId,
        UUID projectId,
        String taskKey,
        String taskTitle,
        UUID authorId,
        String authorUsername,
        String snippet,
        Instant createdAt
) {
}
