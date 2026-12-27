package com.example.demo.tasks.dtos;

import java.util.List;

public record CommentSearchPageResponse(
        List<CommentSearchResponse> items,
        int size,
        boolean hasMore
) {
}
