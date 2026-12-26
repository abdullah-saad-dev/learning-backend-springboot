package com.example.demo.tasks.dtos;

import java.util.List;

public record CommentPageResponse(
        List<TaskCommentResponse> items,
        int size,
        String nextCursor,
        boolean hasMore
) {
}
