package com.example.demo.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Background relay that claims due {@code PENDING} rows from {@code outbox_events} using
 * {@code FOR UPDATE SKIP LOCKED}, releases the DB transaction immediately, and dispatches
 * SMTP sends on the bounded {@code emailTaskExecutor}.
 * <p>
 * Transient SMTP failures retry with configured exponential backoff until {@code maxAttempts},
 * after which the row is marked {@code FAILED}. If the in-memory worker queue is full, rejected
 * rows are returned to {@code PENDING} without consuming a retry attempt.
 */
@Slf4j
@Service
public class OutboxRelayService {

    private static final int MAX_ERROR_LENGTH = 1000;
    private static final String REQUEST_ID_MDC_KEY = "requestId";

    private final OutboxEventRepository outboxEventRepository;
    private final JavaMailSender mailSender;
    private final TransactionTemplate transactionTemplate;
    private final Executor emailTaskExecutor;
    private final Clock clock;
    private final String mailFrom;
    private final boolean relayEnabled;
    private final int batchSize;
    private final int maxAttempts;
    private final List<Long> retryDelaysSeconds;
    private final long processingLeaseSeconds;
    private final Counter emailSentCounter;
    private final Counter emailRetriesCounter;
    private final Counter emailFailuresCounter;
    private final Counter poolRejectedCounter;
    private final Counter recoveredCounter;

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            JavaMailSender mailSender,
            TransactionTemplate transactionTemplate,
            @Qualifier("emailTaskExecutor") Executor emailTaskExecutor,
            Clock clock,
            MeterRegistry meterRegistry,
            @Value("${app.mail.from:no-reply@managable.local}") String mailFrom,
            @Value("${app.outbox.relay-enabled:true}") boolean relayEnabled,
            @Value("${app.outbox.batch-size:20}") int batchSize,
            @Value("${app.outbox.max-attempts:6}") int maxAttempts,
            @Value("${app.outbox.retry-delays-seconds:30,120,600,1800,7200}") String retryDelaysConfig,
            @Value("${app.outbox.processing-lease-seconds:300}") long processingLeaseSeconds) {
        this.outboxEventRepository = outboxEventRepository;
        this.mailSender = mailSender;
        this.transactionTemplate = transactionTemplate;
        this.emailTaskExecutor = emailTaskExecutor;
        this.clock = clock;
        this.mailFrom = mailFrom;
        this.relayEnabled = relayEnabled;
        this.batchSize = Math.max(batchSize, 1);
        this.maxAttempts = Math.max(maxAttempts, 1);
        this.retryDelaysSeconds = parseRetryDelays(retryDelaysConfig);
        this.processingLeaseSeconds = Math.max(processingLeaseSeconds, 1);
        this.emailSentCounter = Counter.builder("notifications.email.sent")
                .description("Outbox notification emails sent successfully")
                .register(meterRegistry);
        this.emailRetriesCounter = Counter.builder("notifications.email.retries")
                .description("Outbox notification email retry attempts scheduled")
                .register(meterRegistry);
        this.emailFailuresCounter = Counter.builder("notifications.email.failures")
                .description("Outbox notification emails permanently failed")
                .register(meterRegistry);
        this.poolRejectedCounter = Counter.builder("notifications.email.pool.rejected")
                .description("Outbox email jobs rejected because the worker pool queue was full")
                .register(meterRegistry);
        this.recoveredCounter = Counter.builder("outbox.events.recovered")
                .description("Expired PROCESSING outbox events recovered back to PENDING")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:5000}")
    public void scheduledPoll() {
        if (!relayEnabled) {
            return;
        }
        recoverStuckProcessing();
        pollAndDispatch();
    }

    public int recoverStuckProcessing() {
        Integer recovered = transactionTemplate.execute(status ->
                outboxEventRepository.recoverExpiredProcessing(clock.instant()));
        int count = recovered != null ? recovered : 0;
        if (count > 0) {
            recoveredCounter.increment(count);
            log.atWarn()
                    .setMessage("recovered expired PROCESSING outbox events back to PENDING")
                    .addKeyValue("recoveredCount", count)
                    .log();
        }
        return count;
    }

    public int pollAndDispatch() {
        List<ClaimedEmailJob> claimed = transactionTemplate.execute(status -> {
            Instant now = clock.instant();
            Instant leaseUntil = now.plusSeconds(processingLeaseSeconds);
            List<OutboxEvent> due = outboxEventRepository.claimDueBatch(now, batchSize);
            if (due.isEmpty()) {
                return List.of();
            }
            List<ClaimedEmailJob> jobs = new ArrayList<>(due.size());
            for (OutboxEvent event : due) {
                event.setStatus(OutboxStatus.PROCESSING);
                event.setNextAttemptAt(leaseUntil);
                outboxEventRepository.save(event);
                jobs.add(toJob(event));
            }
            return jobs;
        });

        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }

        for (ClaimedEmailJob job : claimed) {
            try {
                emailTaskExecutor.execute(() -> dispatchEmailJob(job));
            } catch (RejectedExecutionException ex) {
                poolRejectedCounter.increment();
                log.atWarn()
                        .setMessage("email worker pool full; releasing outbox event back to PENDING")
                        .addKeyValue("eventId", job.id())
                        .addKeyValue("notificationType", job.notificationType())
                        .log();
                releaseToPending(job.id());
            }
        }
        return claimed.size();
    }

    void dispatchEmailJob(ClaimedEmailJob job) {
        String previousRequestId = MDC.get(REQUEST_ID_MDC_KEY);
        try {
            if (job.requestId() != null && !job.requestId().isBlank()) {
                MDC.put(REQUEST_ID_MDC_KEY, job.requestId());
            }
            if (isBlank(job.to()) || isBlank(job.subject()) || isBlank(job.body())) {
                markPermanentlyFailed(job.id(), "Invalid outbox email payload: missing to, subject, or body");
                return;
            }
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(mailFrom);
            message.setTo(job.to());
            message.setSubject(job.subject());
            message.setText(job.body());
            mailSender.send(message);

            markSent(job);
        } catch (Exception ex) {
            handleFailure(job, ex);
        } finally {
            if (previousRequestId != null) {
                MDC.put(REQUEST_ID_MDC_KEY, previousRequestId);
            } else {
                MDC.remove(REQUEST_ID_MDC_KEY);
            }
        }
    }

    private void releaseToPending(UUID eventId) {
        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(eventId).ifPresent(event -> {
                    event.setStatus(OutboxStatus.PENDING);
                    event.setNextAttemptAt(clock.instant());
                    outboxEventRepository.save(event);
                }));
    }

    private void markSent(ClaimedEmailJob job) {
        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(job.id()).ifPresent(event -> {
                    event.setStatus(OutboxStatus.SENT);
                    event.setProcessedAt(clock.instant());
                    event.setLastError(null);
                    outboxEventRepository.save(event);
                }));
        emailSentCounter.increment();
        log.atInfo()
                .setMessage("outbox notification email sent")
                .addKeyValue("eventId", job.id())
                .addKeyValue("type", job.notificationType())
                .addKeyValue("email", job.to())
                .log();
    }

    private void markPermanentlyFailed(UUID eventId, String errorMessage) {
        String truncated = truncate(errorMessage);
        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(eventId).ifPresent(event -> {
                    event.setAttempts(event.getAttempts() + 1);
                    event.setStatus(OutboxStatus.FAILED);
                    event.setProcessedAt(clock.instant());
                    event.setLastError(truncated);
                    outboxEventRepository.save(event);
                }));
        emailFailuresCounter.increment();
        log.atError()
                .setMessage("outbox event marked FAILED due to invalid payload")
                .addKeyValue("eventId", eventId)
                .addKeyValue("error", truncated)
                .log();
    }

    private void handleFailure(ClaimedEmailJob job, Exception ex) {
        String error = truncate(ex.getClass().getSimpleName()
                + (ex.getMessage() != null ? ": " + ex.getMessage() : ""));
        Instant now = clock.instant();

        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(job.id()).ifPresent(event -> {
                    int nextAttempts = event.getAttempts() + 1;
                    event.setAttempts(nextAttempts);
                    event.setLastError(error);
                    if (nextAttempts >= maxAttempts) {
                        event.setStatus(OutboxStatus.FAILED);
                        event.setProcessedAt(now);
                        emailFailuresCounter.increment();
                        log.atError()
                                .setMessage("outbox email permanently failed after exhausting retries")
                                .addKeyValue("eventId", job.id())
                                .addKeyValue("attempts", nextAttempts)
                                .addKeyValue("type", job.notificationType())
                                .addKeyValue("email", job.to())
                                .setCause(ex)
                                .log();
                    } else {
                        long delaySeconds = delayForRetry(nextAttempts);
                        event.setStatus(OutboxStatus.PENDING);
                        event.setNextAttemptAt(now.plusSeconds(delaySeconds));
                        emailRetriesCounter.increment();
                        log.atWarn()
                                .setMessage("outbox email failed; scheduled retry")
                                .addKeyValue("eventId", job.id())
                                .addKeyValue("attempts", nextAttempts)
                                .addKeyValue("retryDelaySeconds", delaySeconds)
                                .addKeyValue("type", job.notificationType())
                                .addKeyValue("email", job.to())
                                .setCause(ex)
                                .log();
                    }
                    outboxEventRepository.save(event);
                }));
    }

    private long delayForRetry(int attemptNumber) {
        int idx = Math.min(Math.max(attemptNumber - 1, 0), retryDelaysSeconds.size() - 1);
        return retryDelaysSeconds.get(idx);
    }

    private static List<Long> parseRetryDelays(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of(30L, 120L, 600L, 1800L, 7200L);
        }
        List<Long> parsed = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Long::parseLong)
                .filter(v -> v > 0)
                .toList();
        return parsed.isEmpty() ? List.of(30L, 120L, 600L, 1800L, 7200L) : parsed;
    }

    private static ClaimedEmailJob toJob(OutboxEvent event) {
        Map<String, Object> payload = event.getPayload() != null ? event.getPayload() : Map.of();
        return new ClaimedEmailJob(
                event.getId(),
                asString(payload.get("to")),
                asString(payload.get("subject")),
                asString(payload.get("body")),
                asString(payload.get("notificationType")),
                event.getRequestId()
        );
    }

    private static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }

    record ClaimedEmailJob(
            UUID id,
            String to,
            String subject,
            String body,
            String notificationType,
            String requestId
    ) {
    }
}
