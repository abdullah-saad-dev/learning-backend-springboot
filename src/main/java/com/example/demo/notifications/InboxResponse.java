package com.example.demo.notifications;

import java.util.List;

public record InboxResponse(
        List<NotificationResponse> items,
        long unreadCount
) {
}
