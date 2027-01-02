package com.example.demo.outbox.port;

import java.util.Map;
import java.util.UUID;

/**
 * Provider-agnostic outbox envelope relayed to {@link OutboxMessagePublisher}
 * and routed by {@link #eventType()} to the appropriate broker destination.
 */
public record OutboxMessage(
        UUID eventId,
        String aggregateType,
        UUID aggregateId,
        String eventType,
        Map<String, Object> payload,
        String requestId,
        String traceparent
) {
    public static final String EVENT_EMAIL_NOTIFICATION = "EMAIL_NOTIFICATION";
    public static final String EVENT_USER_DELETED = "USER_DELETED";

    public OutboxMessage(UUID eventId,
                         String aggregateType,
                         UUID aggregateId,
                         String eventType,
                         Map<String, Object> payload,
                         String requestId) {
        this(eventId, aggregateType, aggregateId, eventType, payload, requestId, null);
    }
}
