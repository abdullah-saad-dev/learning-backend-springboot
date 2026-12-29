package com.example.demo.outbox.port;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Technology-agnostic message contract for asynchronous notification email delivery.
 */
public record OutboxEmailMessage(
        UUID eventId,
        String aggregateType,
        UUID aggregateId,
        String to,
        String subject,
        String body,
        String notificationType,
        String requestId
) {
    public static OutboxEmailMessage from(OutboxMessage message) {
        if (message == null || message.eventId() == null) {
            throw new IllegalArgumentException("Outbox email message and eventId are required");
        }
        Map<String, Object> payload = message.payload() != null ? message.payload() : Map.of();
        String to = asString(payload.get("to"));
        String subject = asString(payload.get("subject"));
        String body = asString(payload.get("body"));
        if (isBlank(to) || isBlank(subject) || isBlank(body)) {
            throw new IllegalArgumentException("Invalid outbox email payload: missing to, subject, or body");
        }
        return new OutboxEmailMessage(
                message.eventId(),
                message.aggregateType(),
                message.aggregateId(),
                to,
                subject,
                body,
                asString(payload.get("notificationType")),
                message.requestId()
        );
    }

    public OutboxMessage toOutboxMessage() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("to", to);
        payload.put("subject", subject);
        payload.put("body", body);
        if (notificationType != null && !notificationType.isBlank()) {
            payload.put("notificationType", notificationType);
        }
        return new OutboxMessage(
                eventId,
                aggregateType,
                aggregateId,
                OutboxMessage.EVENT_EMAIL_NOTIFICATION,
                payload,
                requestId
        );
    }

    private static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
