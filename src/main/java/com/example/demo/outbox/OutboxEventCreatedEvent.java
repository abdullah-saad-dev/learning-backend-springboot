package com.example.demo.outbox;

import java.util.UUID;

/**
 * In-process trigger emitted when a new {@code PENDING} {@link OutboxEvent} is written.
 * Observed at {@code AFTER_COMMIT} by {@link OutboxRelayService} for fast-path publishing,
 * while the scheduled 5-second relay remains a durable safety net.
 */
public record OutboxEventCreatedEvent(UUID eventId) {
}
