package com.example.demo.tasks.dtos;

public record TaskSummaryResponse(
        long openMine,
        long doneMine,
        long openAll
) {
}
