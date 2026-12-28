package com.example.demo.notifications.events;

import java.util.UUID;

/**
 * Cross-replica control message published when a user exceeds the global SSE
 * connection cap and an older stream hosted on another replica must be closed.
 */
public record SseEvictionMessage(
        UUID userId,
        String connectionId,
        String reason
) {
}
