package com.example.demo.outbox.port;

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
}
