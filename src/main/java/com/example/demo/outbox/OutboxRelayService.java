package com.example.demo.outbox;

import com.example.demo.outbox.port.OutboxMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import com.example.demo.tracing.port.TraceContextPropagator;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Broker-agnostic, event-type-agnostic outbox relay that publishes committed {@code PENDING}
 * rows from {@code outbox_events} to {@link OutboxMessagePublisher} (Kafka today, AWS SQS later).
 * <p>
 * Combines an {@code AFTER_COMMIT} fast-path nudge (~10ms latency) with a 5-second
 * {@code FOR UPDATE SKIP LOCKED} safety-net poll so rows stay durable in PostgreSQL
 * whenever the broker is temporarily unavailable or the JVM crashes mid-publish.
 */
@Slf4j
@Service
public class OutboxRelayService {

    private static final int MAX_ERROR_LENGTH = 1000;
    private static final String REQUEST_ID_MDC_KEY = "requestId";

    private final OutboxEventRepository outboxEventRepository;
    private final OutboxMessagePublisher messagePublisher;
    private final TransactionTemplate transactionTemplate;
    private final Executor emailTaskExecutor;
    private final Clock clock;
    private final OutboxMetrics metrics;
    private final boolean relayEnabled;
    private final int batchSize;
    private final int maxAttempts;
    private final List<Long> retryDelaysSeconds;
    private final long processingLeaseSeconds;
    private final TraceContextPropagator traceContextPropagator;

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            OutboxMessagePublisher messagePublisher,
            TransactionTemplate transactionTemplate,
            @Qualifier("emailTaskExecutor") Executor emailTaskExecutor,
            Clock clock,
            OutboxMetrics metrics,
            @Value("${app.outbox.relay-enabled:true}") boolean relayEnabled,
            @Value("${app.outbox.batch-size:20}") int batchSize,
            @Value("${app.outbox.max-attempts:6}") int maxAttempts,
            @Value("${app.outbox.retry-delays-seconds:30,120,600,1800,7200}") String retryDelaysConfig,
            @Value("${app.outbox.processing-lease-seconds:300}") long processingLeaseSeconds) {
        this(outboxEventRepository, messagePublisher, transactionTemplate, emailTaskExecutor, clock, metrics,
                relayEnabled, batchSize, maxAttempts, retryDelaysConfig, processingLeaseSeconds,
                TraceContextPropagator.NO_OP);
    }

    @Autowired
    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            OutboxMessagePublisher messagePublisher,
            TransactionTemplate transactionTemplate,
            @Qualifier("emailTaskExecutor") Executor emailTaskExecutor,
            Clock clock,
            OutboxMetrics metrics,
            @Value("${app.outbox.relay-enabled:true}") boolean relayEnabled,
            @Value("${app.outbox.batch-size:20}") int batchSize,
            @Value("${app.outbox.max-attempts:6}") int maxAttempts,
            @Value("${app.outbox.retry-delays-seconds:30,120,600,1800,7200}") String retryDelaysConfig,
            @Value("${app.outbox.processing-lease-seconds:300}") long processingLeaseSeconds,
            TraceContextPropagator traceContextPropagator) {
        this.outboxEventRepository = outboxEventRepository;
        this.messagePublisher = messagePublisher;
        this.transactionTemplate = transactionTemplate;
        this.emailTaskExecutor = emailTaskExecutor;
        this.clock = clock;
        this.metrics = metrics;
        this.relayEnabled = relayEnabled;
        this.batchSize = Math.max(batchSize, 1);
        this.maxAttempts = Math.max(maxAttempts, 1);
        this.retryDelaysSeconds = parseRetryDelays(retryDelaysConfig);
        this.processingLeaseSeconds = Math.max(processingLeaseSeconds, 1);
        this.traceContextPropagator = traceContextPropagator != null
                ? traceContextPropagator
                : TraceContextPropagator.NO_OP;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxEventCreated(OutboxEventCreatedEvent event) {
        if (!relayEnabled || event == null || event.eventId() == null) {
            return;
        }
        try {
            emailTaskExecutor.execute(() -> claimAndPublishSingle(event.eventId()));
        } catch (RejectedExecutionException ex) {
            metrics.recordPoolRejected();
            log.atDebug()
                    .setMessage("fast-path outbox publish deferred to scheduled safety-net relay")
                    .addKeyValue("eventId", event.eventId())
                    .log();
        }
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
            metrics.recordRecovered(count);
            log.atWarn()
                    .setMessage("recovered expired PROCESSING outbox events back to PENDING")
                    .addKeyValue("recoveredCount", count)
                    .log();
        }
        return count;
    }

    public int pollAndDispatch() {
        List<OutboxMessage> claimed = transactionTemplate.execute(status -> {
            Instant now = clock.instant();
            Instant leaseUntil = now.plusSeconds(processingLeaseSeconds);
            List<OutboxEvent> due = outboxEventRepository.claimDueBatch(now, batchSize);
            if (due.isEmpty()) {
                return List.of();
            }
            List<OutboxMessage> jobs = new ArrayList<>(due.size());
            for (OutboxEvent event : due) {
                event.setStatus(OutboxStatus.PROCESSING);
                event.setNextAttemptAt(leaseUntil);
                outboxEventRepository.save(event);
                jobs.add(toMessage(event));
            }
            return jobs;
        });

        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }

        for (OutboxMessage job : claimed) {
            try {
                emailTaskExecutor.execute(() -> publishJob(job));
            } catch (RejectedExecutionException ex) {
                metrics.recordPoolRejected();
                log.atWarn()
                        .setMessage("worker pool full; releasing outbox event back to PENDING")
                        .addKeyValue("eventId", job.eventId())
                        .addKeyValue("eventType", job.eventType())
                        .log();
                releaseToPending(job.eventId());
            }
        }
        return claimed.size();
    }

    void claimAndPublishSingle(UUID eventId) {
        OutboxMessage claimed = transactionTemplate.execute(status -> {
            Instant now = clock.instant();
            Optional<OutboxEvent> maybeEvent = outboxEventRepository.claimById(eventId, now);
            if (maybeEvent.isEmpty()) {
                return null;
            }
            OutboxEvent event = maybeEvent.get();
            event.setStatus(OutboxStatus.PROCESSING);
            event.setNextAttemptAt(now.plusSeconds(processingLeaseSeconds));
            outboxEventRepository.save(event);
            return toMessage(event);
        });

        if (claimed != null) {
            publishJob(claimed);
        }
    }

    void publishJob(OutboxMessage job) {
        String previousRequestId = MDC.get(REQUEST_ID_MDC_KEY);
        try {
            if (job.requestId() != null && !job.requestId().isBlank()) {
                MDC.put(REQUEST_ID_MDC_KEY, job.requestId());
            }
            Map<String, String> spanTags = Map.of(
                    "outbox.event_type", job.eventType() != null ? job.eventType() : "UNKNOWN",
                    "outbox.event_id", job.eventId() != null ? job.eventId().toString() : ""
            );
            traceContextPropagator.runInSpan("outbox.relay.publish", job.traceparent(), spanTags,
                    () -> messagePublisher.publish(job));
            markSent(job);
        } catch (IllegalArgumentException ex) {
            markPermanentlyFailed(job.eventId(), ex.getMessage());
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

    private void markSent(OutboxMessage job) {
        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(job.eventId()).ifPresent(event -> {
                    event.setStatus(OutboxStatus.SENT);
                    event.setProcessedAt(clock.instant());
                    event.setLastError(null);
                    outboxEventRepository.save(event);
                }));
        log.atDebug()
                .setMessage("outbox event published to message broker")
                .addKeyValue("eventId", job.eventId())
                .addKeyValue("eventType", job.eventType())
                .addKeyValue("aggregateId", job.aggregateId())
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
        metrics.recordEmailFailure();
        log.atError()
                .setMessage("outbox event marked FAILED due to invalid payload or unsupported event type")
                .addKeyValue("eventId", eventId)
                .addKeyValue("error", truncated)
                .log();
    }

    private void handleFailure(OutboxMessage job, Exception ex) {
        String error = truncate(ex.getClass().getSimpleName()
                + (ex.getMessage() != null ? ": " + ex.getMessage() : ""));
        Instant now = clock.instant();

        transactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findById(job.eventId()).ifPresent(event -> {
                    int nextAttempts = event.getAttempts() + 1;
                    event.setAttempts(nextAttempts);
                    event.setLastError(error);
                    if (nextAttempts >= maxAttempts) {
                        event.setStatus(OutboxStatus.FAILED);
                        event.setProcessedAt(now);
                        metrics.recordEmailFailure();
                        log.atError()
                                .setMessage("outbox publish permanently failed after exhausting retries")
                                .addKeyValue("eventId", job.eventId())
                                .addKeyValue("attempts", nextAttempts)
                                .addKeyValue("eventType", job.eventType())
                                .addKeyValue("aggregateId", job.aggregateId())
                                .setCause(ex)
                                .log();
                    } else {
                        long delaySeconds = delayForRetry(nextAttempts);
                        event.setStatus(OutboxStatus.PENDING);
                        event.setNextAttemptAt(now.plusSeconds(delaySeconds));
                        metrics.recordEmailRetry();
                        log.atWarn()
                                .setMessage("outbox publish failed; scheduled retry")
                                .addKeyValue("eventId", job.eventId())
                                .addKeyValue("attempts", nextAttempts)
                                .addKeyValue("retryDelaySeconds", delaySeconds)
                                .addKeyValue("eventType", job.eventType())
                                .addKeyValue("aggregateId", job.aggregateId())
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

    private static OutboxMessage toMessage(OutboxEvent event) {
        Map<String, Object> payload = event.getPayload() != null ? event.getPayload() : Map.of();
        return new OutboxMessage(
                event.getId(),
                event.getAggregateType(),
                event.getAggregateId(),
                event.getEventType(),
                payload,
                event.getRequestId(),
                event.getTraceparent()
        );
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }
}
