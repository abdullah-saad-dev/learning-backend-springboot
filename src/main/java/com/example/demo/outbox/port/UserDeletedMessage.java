package com.example.demo.outbox.port;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Technology-agnostic message contract for asynchronous post-deletion account cleanup
 * and downstream multi-service fan-out.
 */
public record UserDeletedMessage(
        UUID eventId,
        UUID userId,
        String email,
        String avatarUrl,
        String requestId
) {
    public static UserDeletedMessage from(OutboxMessage message) {
        if (message == null || message.eventId() == null) {
            throw new IllegalArgumentException("Outbox user-deleted message and eventId are required");
        }
        Map<String, Object> payload = message.payload() != null ? message.payload() : Map.of();
        UUID userId = parseUuid(payload.get("userId"), message.aggregateId());
        String email = asString(payload.get("email"));
        String avatarUrl = asString(payload.get("avatarUrl"));
        if (userId == null || email == null || email.isBlank()) {
            throw new IllegalArgumentException("Invalid USER_DELETED payload: missing userId or email");
        }
        return new UserDeletedMessage(message.eventId(), userId, email, avatarUrl, message.requestId());
    }

    public OutboxMessage toOutboxMessage() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("userId", userId.toString());
        payload.put("email", email);
        if (avatarUrl != null && !avatarUrl.isBlank()) {
            payload.put("avatarUrl", avatarUrl);
        }
        return new OutboxMessage(
                eventId,
                "USER",
                userId,
                OutboxMessage.EVENT_USER_DELETED,
                payload,
                requestId
        );
    }

    private static UUID parseUuid(Object raw, UUID fallback) {
        if (raw == null) {
            return fallback;
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid USER_DELETED payload: malformed userId", ex);
        }
    }

    private static String asString(Object value) {
        return value != null ? value.toString() : null;
    }
}
