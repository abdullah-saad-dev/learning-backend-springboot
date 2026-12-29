package com.example.demo.outbox;

import com.example.demo.PostgresTestContainer;
import com.example.demo.audit.AuditLog;
import com.example.demo.audit.AuditLogPartitionManager;
import com.example.demo.audit.AuditLogRepository;
import com.example.demo.auth.repository.EmailVerificationOtpRepository;
import com.example.demo.auth.repository.RefreshTokenRepository;
import com.example.demo.auth.service.SweepingService;
import com.example.demo.notifications.entity.Notification;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.notifications.repository.NotificationRepository;
import com.example.demo.outbox.port.OutboxEmailMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.relay-enabled=false")
@Import(PostgresTestContainer.class)
class OutboxRelayServiceTest {

    private static final Instant START_TIME = Instant.parse("2026-12-26T12:00:00Z");

    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private ProcessedOutboxEventRepository processedOutboxEventRepository;
    @Autowired
    private RefreshTokenRepository refreshTokenRepository;
    @Autowired
    private EmailVerificationOtpRepository otpRepository;
    @Autowired
    private NotificationRepository notificationRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private AuditLogPartitionManager auditLogPartitionManager;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    @Qualifier("emailTaskExecutor")
    private ThreadPoolTaskExecutor emailTaskExecutor;

    private MutableClock clock;
    private SimpleMeterRegistry meterRegistry;
    private OutboxMetrics outboxMetrics;
    private List<OutboxEmailMessage> publishedMessages;
    private RuntimeException nextPublishError;
    private OutboxRelayService relay;

    @BeforeEach
    void setUp() {
        jdbc.execute("truncate table processed_outbox_events, outbox_events, notifications, audit_logs, refresh_tokens, email_verification_otps, users cascade");
        clock = new MutableClock(START_TIME);
        meterRegistry = new SimpleMeterRegistry();
        outboxMetrics = new OutboxMetrics(meterRegistry);
        publishedMessages = new ArrayList<>();
        nextPublishError = null;
        relay = newRelay(Runnable::run);
    }

    @Test
    void happyPathPublishesViaPortAndMarksEventSent() {
        OutboxEvent saved = insertEvent(OutboxStatus.PENDING, 0, START_TIME, null);

        int claimed = relay.pollAndDispatch();

        assertThat(claimed).isEqualTo(1);
        assertThat(publishedMessages).hasSize(1);
        OutboxEmailMessage msg = publishedMessages.getFirst();
        assertThat(msg.eventId()).isEqualTo(saved.getId());
        assertThat(msg.to()).isEqualTo("alice@example.com");
        assertThat(msg.subject()).isEqualTo("Task assigned");

        OutboxEvent updated = outboxEventRepository.findById(saved.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OutboxStatus.SENT);
        assertThat(updated.getProcessedAt()).isEqualTo(START_TIME);
        assertThat(updated.getLastError()).isNull();
        assertThat(meterRegistry.get("notifications.email.failures").counter().count()).isZero();
    }

    @Test
    void transientPublishFailuresBackoffAndEventuallyMarkFailed() {
        OutboxEvent saved = insertEvent(OutboxStatus.PENDING, 0, START_TIME, null);
        nextPublishError = new IllegalStateException("Kafka temporarily unavailable");

        // Attempt 1 fails -> backoff +30s
        relay.pollAndDispatch();
        OutboxEvent after1 = outboxEventRepository.findById(saved.getId()).orElseThrow();
        assertThat(after1.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(after1.getAttempts()).isEqualTo(1);
        assertThat(after1.getNextAttemptAt()).isEqualTo(START_TIME.plusSeconds(30));
        assertThat(after1.getLastError()).contains("IllegalStateException");
        assertThat(after1.getProcessedAt()).isNull();

        // Too early: should not be claimed yet
        assertThat(relay.pollAndDispatch()).isZero();

        // Attempt 2 fails -> backoff +120s
        clock.set(START_TIME.plusSeconds(30));
        relay.pollAndDispatch();
        OutboxEvent after2 = outboxEventRepository.findById(saved.getId()).orElseThrow();
        assertThat(after2.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(after2.getAttempts()).isEqualTo(2);
        assertThat(after2.getNextAttemptAt()).isEqualTo(clock.instant().plusSeconds(120));

        // Fast-forward through remaining attempts 3, 4, 5, 6 (max-attempts = 6)
        long[] expectedDelaysAfterAttempt = {600, 1800, 7200};
        for (long expectedDelay : expectedDelaysAfterAttempt) {
            OutboxEvent curr = outboxEventRepository.findById(saved.getId()).orElseThrow();
            clock.set(curr.getNextAttemptAt());
            relay.pollAndDispatch();
            OutboxEvent next = outboxEventRepository.findById(saved.getId()).orElseThrow();
            assertThat(next.getStatus()).isEqualTo(OutboxStatus.PENDING);
            assertThat(next.getNextAttemptAt()).isEqualTo(clock.instant().plusSeconds(expectedDelay));
        }

        // Attempt 6 exhausts maxAttempts -> FAILED
        OutboxEvent beforeFinal = outboxEventRepository.findById(saved.getId()).orElseThrow();
        clock.set(beforeFinal.getNextAttemptAt());
        relay.pollAndDispatch();

        OutboxEvent finalState = outboxEventRepository.findById(saved.getId()).orElseThrow();
        assertThat(finalState.getStatus()).isEqualTo(OutboxStatus.FAILED);
        assertThat(finalState.getAttempts()).isEqualTo(6);
        assertThat(finalState.getProcessedAt()).isEqualTo(clock.instant());
        assertThat(finalState.getLastError()).contains("Kafka temporarily unavailable");

        // No longer claimed
        clock.set(clock.instant().plus(Duration.ofHours(5)));
        assertThat(relay.pollAndDispatch()).isZero();
        assertThat(meterRegistry.get("notifications.email.retries").counter().count()).isEqualTo(5.0);
        assertThat(meterRegistry.get("notifications.email.failures").counter().count()).isEqualTo(1.0);
    }

    @Test
    void recoversExpiredProcessingLeaseBackToPending() {
        OutboxEvent stuck = insertEvent(OutboxStatus.PROCESSING, 1, START_TIME.minusSeconds(10), null);
        OutboxEvent active = insertEvent(OutboxStatus.PROCESSING, 0, START_TIME.plusSeconds(120), null);

        int recovered = relay.recoverStuckProcessing();

        assertThat(recovered).isEqualTo(1);
        assertThat(outboxEventRepository.findById(stuck.getId()).orElseThrow().getStatus())
                .isEqualTo(OutboxStatus.PENDING);
        assertThat(outboxEventRepository.findById(active.getId()).orElseThrow().getStatus())
                .isEqualTo(OutboxStatus.PROCESSING);
        assertThat(meterRegistry.get("outbox.events.recovered").counter().count()).isEqualTo(1.0);
    }

    @Test
    void rejectedExecutionReleasesRowBackToPendingWithoutIncrementingAttempts() {
        OutboxEvent saved = insertEvent(OutboxStatus.PENDING, 0, START_TIME, null);
        OutboxRelayService rejectingRelay = newRelay(task -> {
            throw new RejectedExecutionException("queue full");
        });

        int claimed = rejectingRelay.pollAndDispatch();

        assertThat(claimed).isEqualTo(1);
        OutboxEvent reloaded = outboxEventRepository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(reloaded.getAttempts()).isZero();
        assertThat(reloaded.getNextAttemptAt()).isEqualTo(START_TIME);
        assertThat(publishedMessages).isEmpty();
        assertThat(meterRegistry.get("notifications.email.pool.rejected").counter().count()).isEqualTo(1.0);
    }

    @Test
    void sweepingServicePurgesSentAfter24hFailedAfter7dAndProcessedAfter7d() {
        OutboxEvent oldSent = insertEvent(OutboxStatus.SENT, 0, START_TIME, START_TIME.minus(Duration.ofHours(25)));
        OutboxEvent freshSent = insertEvent(OutboxStatus.SENT, 0, START_TIME, START_TIME.minus(Duration.ofHours(12)));
        OutboxEvent oldFailed = insertEvent(OutboxStatus.FAILED, 6, START_TIME, START_TIME.minus(Duration.ofDays(8)));
        OutboxEvent recentFailed = insertEvent(OutboxStatus.FAILED, 6, START_TIME, START_TIME.minus(Duration.ofDays(3)));
        OutboxEvent pending = insertEvent(OutboxStatus.PENDING, 0, START_TIME, null);

        UUID oldProcessedId = UUID.randomUUID();
        UUID recentProcessedId = UUID.randomUUID();
        processedOutboxEventRepository.saveAndFlush(new ProcessedOutboxEvent(oldProcessedId, START_TIME.minus(Duration.ofDays(8))));
        processedOutboxEventRepository.saveAndFlush(new ProcessedOutboxEvent(recentProcessedId, START_TIME.minus(Duration.ofDays(2))));

        SweepingService sweepingService = newSweepingService();
        transactionTemplate.executeWithoutResult(status -> sweepingService.sweep());

        assertThat(outboxEventRepository.findById(oldSent.getId())).isEmpty();
        assertThat(outboxEventRepository.findById(oldFailed.getId())).isEmpty();
        assertThat(outboxEventRepository.findById(freshSent.getId())).isPresent();
        assertThat(outboxEventRepository.findById(recentFailed.getId())).isPresent();
        assertThat(outboxEventRepository.findById(pending.getId())).isPresent();
        assertThat(processedOutboxEventRepository.findById(oldProcessedId)).isEmpty();
        assertThat(processedOutboxEventRepository.findById(recentProcessedId)).isPresent();
        assertThat(meterRegistry.get("sweep.deleted").tag("target", "outbox_sent").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("sweep.deleted").tag("target", "outbox_failed").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("sweep.deleted").tag("target", "processed_outbox").counter().count()).isEqualTo(1.0);
    }

    @Test
    void sweepingServicePurgesArchivedNotificationsAfter90dAndAuditLogsAfter180d() {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, 'sweepuser', 'sweep@example.com', 'x', 'USER', true)""", userId);

        Notification oldArchived = insertNotification(
                userId, START_TIME.minus(Duration.ofDays(120)), null, START_TIME.minus(Duration.ofDays(91)));
        Notification recentArchived = insertNotification(
                userId, START_TIME.minus(Duration.ofDays(60)), null, START_TIME.minus(Duration.ofDays(30)));
        Notification oldUnarchivedRead = insertNotification(
                userId, START_TIME.minus(Duration.ofDays(120)), START_TIME.minus(Duration.ofDays(119)), null);
        Notification oldUnarchivedUnread = insertNotification(
                userId, START_TIME.minus(Duration.ofDays(120)), null, null);

        AuditLog oldAudit = insertAuditLog(START_TIME.minus(Duration.ofDays(181)));
        AuditLog recentAudit = insertAuditLog(START_TIME.minus(Duration.ofDays(60)));

        SweepingService sweepingService = newSweepingService();
        transactionTemplate.executeWithoutResult(status -> sweepingService.sweep());

        assertThat(notificationRepository.findById(oldArchived.getId())).isEmpty();
        assertThat(notificationRepository.findById(recentArchived.getId())).isPresent();
        assertThat(notificationRepository.findById(oldUnarchivedRead.getId())).isPresent();
        assertThat(notificationRepository.findById(oldUnarchivedUnread.getId())).isPresent();
        assertThat(auditLogRepository.findById(oldAudit.getId())).isEmpty();
        assertThat(auditLogRepository.findById(recentAudit.getId())).isPresent();
        assertThat(meterRegistry.get("sweep.deleted").tag("target", "archived_notifications").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("sweep.deleted").tag("target", "audit_logs").counter().count()).isEqualTo(1.0);
    }

    @Test
    void emailTaskExecutorIsBoundedAndPropagatesMdc() throws InterruptedException {
        assertThat(emailTaskExecutor.getCorePoolSize()).isEqualTo(2);
        assertThat(emailTaskExecutor.getMaxPoolSize()).isEqualTo(4);
        assertThat(emailTaskExecutor.getQueueCapacity()).isEqualTo(100);

        AtomicReference<String> workerRequestId = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        MDC.put("requestId", "req-mdc-42");
        try {
            emailTaskExecutor.execute(() -> {
                workerRequestId.set(MDC.get("requestId"));
                latch.countDown();
            });
        } finally {
            MDC.clear();
        }

        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerRequestId.get()).isEqualTo("req-mdc-42");
    }

    private SweepingService newSweepingService() {
        return new SweepingService(
                refreshTokenRepository,
                otpRepository,
                outboxEventRepository,
                processedOutboxEventRepository,
                notificationRepository,
                auditLogRepository,
                auditLogPartitionManager,
                jdbc,
                clock,
                meterRegistry,
                Duration.ofHours(24),
                Duration.ofDays(7),
                Duration.ofDays(7),
                Duration.ofDays(90),
                Duration.ofDays(180)
        );
    }

    private OutboxRelayService newRelay(Executor executor) {
        OutboxMessagePublisher fakePublisher = message -> {
            if (nextPublishError != null) {
                throw nextPublishError;
            }
            publishedMessages.add(message);
        };
        return new OutboxRelayService(
                outboxEventRepository,
                fakePublisher,
                transactionTemplate,
                executor,
                clock,
                outboxMetrics,
                true,
                20,
                6,
                "30,120,600,1800,7200",
                300
        );
    }

    private OutboxEvent insertEvent(OutboxStatus status, int attempts, Instant nextAttemptAt, Instant processedAt) {
        return outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .aggregateType("TASK")
                .aggregateId(UUID.randomUUID())
                .eventType("EMAIL_NOTIFICATION")
                .payload(Map.of(
                        "to", "alice@example.com",
                        "subject", "Task assigned",
                        "body", "You have a new task.",
                        "notificationType", "task_assigned"
                ))
                .status(status)
                .attempts(attempts)
                .nextAttemptAt(nextAttemptAt)
                .requestId("req-outbox")
                .createdAt(START_TIME)
                .processedAt(processedAt)
                .build());
    }

    private Notification insertNotification(UUID recipientId, Instant createdAt, Instant readAt, Instant archivedAt) {
        return notificationRepository.saveAndFlush(Notification.builder()
                .recipientId(recipientId)
                .type(NotificationType.TASK_ASSIGNED)
                .title("Test notification")
                .body("body")
                .createdAt(createdAt)
                .readAt(readAt)
                .archivedAt(archivedAt)
                .build());
    }

    private AuditLog insertAuditLog(Instant createdAt) {
        return auditLogRepository.saveAndFlush(AuditLog.builder()
                .action("TASK_UPDATED")
                .entityType("TASK")
                .entityId(UUID.randomUUID())
                .actorId(UUID.randomUUID())
                .changes(Map.of("title", "test"))
                .createdAt(createdAt)
                .build());
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void set(Instant next) {
            this.current = next;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
