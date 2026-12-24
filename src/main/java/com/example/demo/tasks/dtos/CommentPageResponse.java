package com.example.demo.tasks.dtos;

import java.util.List;

public record CommentPageResponse(
        List<TaskCommentResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasMore
) {
}
