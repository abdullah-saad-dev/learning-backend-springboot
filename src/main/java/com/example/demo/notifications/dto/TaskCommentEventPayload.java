package com.example.demo.notifications.dto;

import com.example.demo.tasks.dtos.TaskCommentResponse;

import java.util.UUID;

/**
 * Payload broadcast over SSE ({@code event: task_comment}) when a task comment is
 * created, updated, or deleted so open task drawers update live without refreshing.
 */
public record TaskCommentEventPayload(
        String action,
        UUID taskId,
        UUID commentId,
        TaskCommentResponse comment
) {
}
