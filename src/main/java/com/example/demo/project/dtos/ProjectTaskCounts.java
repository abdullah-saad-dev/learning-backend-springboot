package com.example.demo.project.dtos;

public record ProjectTaskCounts(
        long total,
        long open,
        long started,
        long done
) {
    public static final ProjectTaskCounts ZERO = new ProjectTaskCounts(0, 0, 0, 0);
}
