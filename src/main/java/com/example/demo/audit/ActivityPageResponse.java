package com.example.demo.audit;

import java.util.List;

public record ActivityPageResponse(
        List<AuditLogResponse> items,
        int size,
        String nextCursor,
        boolean hasMore
) {
}
