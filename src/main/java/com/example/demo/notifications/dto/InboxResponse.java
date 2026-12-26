package com.example.demo.notifications.dto;

import java.util.List;

public record InboxResponse(
        List<NotificationResponse> items,
        long unreadCount,
        int size,
        String nextCursor,
        boolean hasMore
) {
}
