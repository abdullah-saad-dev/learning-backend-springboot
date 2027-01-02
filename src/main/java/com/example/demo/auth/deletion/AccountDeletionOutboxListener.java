package com.example.demo.auth.deletion;

import com.example.demo.auth.events.UserAccountDeletedEvent;
import com.example.demo.outbox.OutboxEvent;
import com.example.demo.outbox.OutboxEventCreatedEvent;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.outbox.port.OutboxMessage;
import com.example.demo.tracing.port.TraceContextPropagator;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-transaction listener that writes a durable {@code USER_DELETED} row into
 * {@code outbox_events} whenever an account is deleted and triggers the relay's
 * {@code AFTER_COMMIT} fast-path nudge so external cleanups (S3 avatar, pending OTP)
 * and future downstream services execute reliably with retries.
 */
@Slf4j
@Component
public class AccountDeletionOutboxListener {

    private static final String REQUEST_ID_MDC_KEY = "requestId";

    private final OutboxEventRepository outboxEventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final TraceContextPropagator traceContextPropagator;

    public AccountDeletionOutboxListener(OutboxEventRepository outboxEventRepository,
                                         ApplicationEventPublisher eventPublisher,
                                         Clock clock) {
        this(outboxEventRepository, eventPublisher, clock, TraceContextPropagator.NO_OP);
    }

    @Autowired
    public AccountDeletionOutboxListener(OutboxEventRepository outboxEventRepository,
                                         ApplicationEventPublisher eventPublisher,
                                         Clock clock,
                                         TraceContextPropagator traceContextPropagator) {
        this.outboxEventRepository = outboxEventRepository;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.traceContextPropagator = traceContextPropagator != null
                ? traceContextPropagator
                : TraceContextPropagator.NO_OP;
    }

    @EventListener
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        if (event == null || event.userId() == null || event.email() == null || event.email().isBlank()) {
            return;
        }
        Instant now = clock.instant();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("userId", event.userId().toString());
        payload.put("email", event.email());
        if (event.avatarUrl() != null && !event.avatarUrl().isBlank()) {
            payload.put("avatarUrl", event.avatarUrl());
        }

        OutboxEvent saved = outboxEventRepository.save(OutboxEvent.builder()
                .aggregateType("USER")
                .aggregateId(event.userId())
                .eventType(OutboxMessage.EVENT_USER_DELETED)
                .payload(payload)
                .status(OutboxStatus.PENDING)
                .attempts(0)
                .nextAttemptAt(now)
                .requestId(MDC.get(REQUEST_ID_MDC_KEY))
                .traceparent(traceContextPropagator.currentTraceparent().orElse(null))
                .createdAt(now)
                .build());

        eventPublisher.publishEvent(new OutboxEventCreatedEvent(saved.getId()));
        log.atDebug()
                .setMessage("queued USER_DELETED outbox event")
                .addKeyValue("eventId", saved.getId())
                .addKeyValue("userId", event.userId())
                .log();
    }
}
