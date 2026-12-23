package com.example.demo.tasks.dtos;

import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.UUID;

// Callers must supply either "status" or legacy "done": omitting both is rejected so a task
// is never silently defaulted to pending. When both are provided, status is authoritative.
// dueDate, assigneeId, and priority are optional: null means no deadline / unassigned / NONE.
public record CreateTaskRequest(
        @NotNull UUID projectId,
        @NotBlank String title,
        String details,
        Boolean done,
        LocalDate dueDate,
        UUID assigneeId,
        TaskStatus status,
        TaskPriority priority
) {
    @AssertTrue(message = "Either status or done must be provided")
    public boolean hasStatusOrDone() {
        return status != null || done != null;
    }
}
