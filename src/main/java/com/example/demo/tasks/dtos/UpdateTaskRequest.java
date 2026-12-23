package com.example.demo.tasks.dtos;

import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.UUID;

// PUT replaces the whole editable state, so an omitted dueDate or assigneeId clears it -
// the client sends back what it read and changes only what the user changed.
// Callers must supply either "status" or legacy "done".
public record UpdateTaskRequest(
        @NotBlank String title,
        String details,
        Boolean done,
        LocalDate dueDate,
        UUID assigneeId,
        @NotNull Long version,
        TaskStatus status,
        TaskPriority priority
) {
    @AssertTrue(message = "Either status or done must be provided")
    public boolean hasStatusOrDone() {
        return status != null || done != null;
    }
}
