package com.example.demo.notifications.dto;

import java.util.List;

/**
 * Outcome of attempting to replay missed notifications after an SSE reconnect.
 * When {@code resyncRequired} is {@code true}, the client should refresh its inbox
 * via {@code GET /api/notifications} instead of applying incremental events.
 */
public record NotificationReplayResult(
        boolean resyncRequired,
        String resyncReason,
        List<NotificationResponse> notifications
) {
    public static NotificationReplayResult replay(List<NotificationResponse> items) {
        return new NotificationReplayResult(false, null, items != null ? items : List.of());
    }

    public static NotificationReplayResult resync(String reason) {
        return new NotificationReplayResult(true, reason, List.of());
    }
}
