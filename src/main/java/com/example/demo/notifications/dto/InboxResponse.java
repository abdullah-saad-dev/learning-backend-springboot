package com.example.demo.notifications.dto;

import java.util.List;

public record InboxResponse(
        List<NotificationResponse> items,
        long unreadCount,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasMore
) {
}
