package com.example.demo.tasks.dtos;

import com.example.demo.auth.entity.User;
import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What the API returns. Keeping this separate from TaskEntity means the JSON contract is not
 * hostage to the database schema: a new column, a renamed field or a lazy association cannot
 * change the response, and nothing about persistence leaks to clients.
 * <p>
 * "version" is the exception: it is deliberately published because a client cannot edit safely
 * without it. Read it here, send it back on the next PUT or PATCH.
 * <p>
 * "assigneeUsername" is included alongside "assigneeId" so task lists can render assignees
 * without eagerly fetching every project's member list on login.
 */
public record TaskResponse(
        UUID id,
        UUID projectId,
        String taskKey,
        int taskNumber,
        String title,
        String details,
        TaskStatus status,
        TaskPriority priority,
        LocalDate dueDate,
        UUID assigneeId,
        String assigneeUsername,
        Instant createdAt,
        boolean done,
        long version
) {

    public static TaskResponse of(Task task) {
        UUID projectId = task.getProject() != null ? task.getProject().getId() : null;
        User assignee = task.getAssignee();
        return new TaskResponse(
                task.getId(),
                projectId,
                task.getTaskKey(),
                task.getTaskNumber(),
                task.getTitle(),
                task.getDetails(),
                task.getStatus(),
                task.getPriority(),
                task.getDueDate(),
                assignee != null ? assignee.getId() : null,
                assignee != null ? assignee.getUsername() : null,
                task.getCreatedAt(),
                task.isDone(),
                task.getVersion()
        );
    }

    public static List<TaskResponse> of(List<Task> tasks) {
        return tasks.stream().map(TaskResponse::of).toList();
    }
}
