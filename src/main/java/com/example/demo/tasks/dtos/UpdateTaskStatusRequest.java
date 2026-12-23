package com.example.demo.tasks.dtos;

import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateTaskStatusRequest(
        @NotNull Long version,
        @NotNull TaskStatus status,
        TaskPriority priority
) {
}
