package com.example.demo.notifications.infrastructure.redis;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Strongly-typed configuration for Redis-backed SSE Pub/Sub channels and global connection leases.
 */
@ConfigurationProperties(prefix = "app.sse.redis")
public record SseRedisProperties(
        Channels channels,
        String keyPrefix,
        long connectionLeaseSeconds
) {
    public SseRedisProperties {
        if (channels == null) {
            channels = new Channels(null, null, null);
        }
        if (keyPrefix == null || keyPrefix.isBlank()) {
            keyPrefix = "managable:sse";
        }
        if (connectionLeaseSeconds <= 0) {
            connectionLeaseSeconds = 90L;
        }
    }

    public record Channels(
            String notifications,
            String comments,
            String evictions
    ) {
        public Channels {
            if (notifications == null || notifications.isBlank()) {
                notifications = "managable:sse:notifications";
            }
            if (comments == null || comments.isBlank()) {
                comments = "managable:sse:comments";
            }
            if (evictions == null || evictions.isBlank()) {
                evictions = "managable:sse:evictions";
            }
        }
    }
}
