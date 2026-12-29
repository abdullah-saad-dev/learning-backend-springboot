package com.example.demo.auth.deletion;

import com.example.demo.auth.otp.port.OtpStore;
import com.example.demo.outbox.OutboxMetrics;
import com.example.demo.outbox.ProcessedOutboxEventRepository;
import com.example.demo.outbox.port.UserDeletedMessage;
import com.example.demo.storage.port.AvatarStorage;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Locale;

/**
 * Broker-agnostic, idempotent post-deletion cleanup service for {@code USER_DELETED} events.
 * <p>
 * Executes retryable external deletions ({@link AvatarStorage#delete} and {@link OtpStore#deleteByEmail})
 * so transient S3/MinIO or Redis outages propagate to the broker's non-blocking retry topics
 * instead of silently leaking orphan files or stale credentials.
 */
@Slf4j
@Service
public class AccountDeletionCleanupService {

    private static final String REQUEST_ID_MDC_KEY = "requestId";

    private final AvatarStorage avatarStorage;
    private final OtpStore otpStore;
    private final ProcessedOutboxEventRepository processedOutboxEventRepository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final OutboxMetrics metrics;

    public AccountDeletionCleanupService(
            AvatarStorage avatarStorage,
            OtpStore otpStore,
            ProcessedOutboxEventRepository processedOutboxEventRepository,
            TransactionTemplate transactionTemplate,
            Clock clock,
            OutboxMetrics metrics) {
        this.avatarStorage = avatarStorage;
        this.otpStore = otpStore;
        this.processedOutboxEventRepository = processedOutboxEventRepository;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.metrics = metrics;
    }

    /**
     * Performs idempotent external cleanup once per {@link UserDeletedMessage#eventId()}.
     *
     * @return {@code true} if cleanup executed, {@code false} if skipped as a duplicate
     */
    public boolean processIdempotently(UserDeletedMessage message) {
        if (message == null || message.eventId() == null || message.userId() == null
                || message.email() == null || message.email().isBlank()) {
            throw new IllegalArgumentException("USER_DELETED message requires eventId, userId, and email");
        }

        String previousRequestId = MDC.get(REQUEST_ID_MDC_KEY);
        try {
            if (message.requestId() != null && !message.requestId().isBlank()) {
                MDC.put(REQUEST_ID_MDC_KEY, message.requestId());
            }

            if (processedOutboxEventRepository.existsById(message.eventId())) {
                metrics.recordUserDeletedDeduplicated();
                log.atInfo()
                        .setMessage("skipping duplicate USER_DELETED cleanup event")
                        .addKeyValue("eventId", message.eventId())
                        .addKeyValue("userId", message.userId())
                        .log();
                return false;
            }

            // Throwing deletes let Kafka @RetryableTopic retry transient S3/Redis outages.
            avatarStorage.extractManagedKey(message.avatarUrl())
                    .ifPresent(avatarStorage::delete);

            String normalizedEmail = message.email().trim().toLowerCase(Locale.ROOT);
            otpStore.deleteByEmail(normalizedEmail);

            transactionTemplate.executeWithoutResult(status ->
                    processedOutboxEventRepository.insertIgnore(message.eventId(), clock.instant()));

            metrics.recordUserDeletedProcessed();
            log.atInfo()
                    .setMessage("completed async account deletion cleanup")
                    .addKeyValue("eventId", message.eventId())
                    .addKeyValue("userId", message.userId())
                    .log();
            return true;
        } finally {
            if (previousRequestId != null) {
                MDC.put(REQUEST_ID_MDC_KEY, previousRequestId);
            } else {
                MDC.remove(REQUEST_ID_MDC_KEY);
            }
        }
    }
}
