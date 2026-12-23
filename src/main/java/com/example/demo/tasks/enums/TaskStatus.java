package com.example.demo.tasks.enums;

public enum TaskStatus {
    BACKLOG,
    TODO,
    IN_PROGRESS,
    IN_REVIEW,
    DONE,
    CANCELLED;

    public boolean isDone() {
        return this == DONE;
    }
}
