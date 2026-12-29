package com.example.demo.auth.service;

import com.example.demo.audit.AuditLogPartitionManager;
import com.example.demo.audit.AuditLogRepository;
import com.example.demo.auth.repository.EmailVerificationOtpRepository;
import com.example.demo.auth.repository.RefreshTokenRepository;
import com.example.demo.notifications.repository.NotificationRepository;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.outbox.ProcessedOutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Daily background maintenance service that purges expired credentials (refresh tokens and
 * unconsumed email verification OTPs), old processed {@code outbox_events} rows, aged archived
 * {@code notifications}, and aged {@code audit_logs} from PostgreSQL.
 */
@Slf4j
@Service
public class SweepingService {

    private static final long SWEEP_ADVISORY_LOCK_KEY = 424242L;

    private final RefreshTokenRepository refreshTokenRepository;
    private final EmailVerificationOtpRepository otpRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ProcessedOutboxEventRepository processedOutboxEventRepository;
    private final NotificationRepository notificationRepository;
    private final AuditLogRepository auditLogRepository;
    private final AuditLogPartitionManager auditLogPartitionManager;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final Duration sentRetention;
    private final Duration failedRetention;
    private final Duration processedOutboxRetention;
    private final Duration archivedNotificationsRetention;
    private final Duration auditLogsRetention;
    private final Counter deletedRefreshTokensCounter;
    private final Counter deletedOtpsCounter;
    private final Counter deletedOutboxSentCounter;
    private final Counter deletedOutboxFailedCounter;
    private final Counter deletedProcessedOutboxCounter;
    private final Counter deletedArchivedNotificationsCounter;
    private final Counter deletedAuditLogsCounter;

    public SweepingService(RefreshTokenRepository refreshTokenRepository,
                           EmailVerificationOtpRepository otpRepository,
                           OutboxEventRepository outboxEventRepository,
                           ProcessedOutboxEventRepository processedOutboxEventRepository,
                           NotificationRepository notificationRepository,
                           AuditLogRepository auditLogRepository,
                           AuditLogPartitionManager auditLogPartitionManager,
                           JdbcTemplate jdbcTemplate,
                           Clock clock,
                           MeterRegistry meterRegistry,
                           @Value("${app.outbox.sent-retention:24h}") Duration sentRetention,
                           @Value("${app.outbox.failed-retention:7d}") Duration failedRetention,
                           @Value("${app.outbox.processed-retention:7d}") Duration processedOutboxRetention,
                           @Value("${app.retention.archived-notifications:90d}") Duration archivedNotificationsRetention,
                           @Value("${app.retention.audit-logs:180d}") Duration auditLogsRetention) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.otpRepository = otpRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.processedOutboxEventRepository = processedOutboxEventRepository;
        this.notificationRepository = notificationRepository;
        this.auditLogRepository = auditLogRepository;
        this.auditLogPartitionManager = auditLogPartitionManager;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.sentRetention = sentRetention;
        this.failedRetention = failedRetention;
        this.processedOutboxRetention = processedOutboxRetention;
        this.archivedNotificationsRetention = archivedNotificationsRetention;
        this.auditLogsRetention = auditLogsRetention;
        this.deletedRefreshTokensCounter = sweepCounter(meterRegistry, "refresh_tokens");
        this.deletedOtpsCounter = sweepCounter(meterRegistry, "otps");
        this.deletedOutboxSentCounter = sweepCounter(meterRegistry, "outbox_sent");
        this.deletedOutboxFailedCounter = sweepCounter(meterRegistry, "outbox_failed");
        this.deletedProcessedOutboxCounter = sweepCounter(meterRegistry, "processed_outbox");
        this.deletedArchivedNotificationsCounter = sweepCounter(meterRegistry, "archived_notifications");
        this.deletedAuditLogsCounter = sweepCounter(meterRegistry, "audit_logs");
    }

    private static Counter sweepCounter(MeterRegistry meterRegistry, String target) {
        return Counter.builder("sweep.deleted")
                .tag("target", target)
                .description("Rows deleted by nightly maintenance sweep")
                .register(meterRegistry);
    }

    /**
     * Nightly scheduled job (03:00 daily) that purges refresh tokens past their absolute expiration
     * timestamp, unconsumed email verification OTPs past their TTL, {@code SENT} outbox rows older
     * than {@code app.outbox.sent-retention} (default 24h), {@code FAILED} outbox rows older
     * than {@code app.outbox.failed-retention} (default 7d), archived notifications older than
     * {@code app.retention.archived-notifications} (default 90d), and audit logs older than
     * {@code app.retention.audit-logs} (default 180d).
     * <p>
     * Uses a PostgreSQL transaction-scoped advisory lock ({@code pg_try_advisory_xact_lock}) so only
     * one application replica executes the cleanup when scaled horizontally.
     */
    @Scheduled(cron = "0 0 3 * * *")
    @Transactional
    public void sweep() {
        Boolean acquired = jdbcTemplate.queryForObject(
                "SELECT pg_try_advisory_xact_lock(?)", Boolean.class, SWEEP_ADVISORY_LOCK_KEY);
        if (!Boolean.TRUE.equals(acquired)) {
            log.debug("skipping expired credential sweep; another replica holds the advisory lock");
            return;
        }
        Instant now = clock.instant();
        int deletedTokens = refreshTokenRepository.deleteByAbsoluteExpiresAtBefore(now);
        int deletedOtps = otpRepository.deleteByExpiresAtBefore(now);
        int deletedSentOutbox = outboxEventRepository.deleteByStatusAndProcessedAtBefore(
                OutboxStatus.SENT, now.minus(sentRetention));
        int deletedFailedOutbox = outboxEventRepository.deleteByStatusAndProcessedAtBefore(
                OutboxStatus.FAILED, now.minus(failedRetention));
        int deletedProcessedOutbox = processedOutboxEventRepository.deleteByProcessedAtBefore(
                now.minus(processedOutboxRetention));
        int deletedArchivedNotifications = notificationRepository.deleteArchivedBefore(
                now.minus(archivedNotificationsRetention));
        Instant auditCutoff = now.minus(auditLogsRetention);
        int createdAuditPartitions = auditLogPartitionManager.ensureUpcomingPartitions(now);
        int droppedAuditPartitions = auditLogPartitionManager.dropExpiredPartitions(auditCutoff);
        int deletedAuditLogs = auditLogRepository.deleteCreatedBefore(auditCutoff);
        if (deletedTokens > 0) {
            deletedRefreshTokensCounter.increment(deletedTokens);
        }
        if (deletedOtps > 0) {
            deletedOtpsCounter.increment(deletedOtps);
        }
        if (deletedSentOutbox > 0) {
            deletedOutboxSentCounter.increment(deletedSentOutbox);
        }
        if (deletedFailedOutbox > 0) {
            deletedOutboxFailedCounter.increment(deletedFailedOutbox);
        }
        if (deletedProcessedOutbox > 0) {
            deletedProcessedOutboxCounter.increment(deletedProcessedOutbox);
        }
        if (deletedArchivedNotifications > 0) {
            deletedArchivedNotificationsCounter.increment(deletedArchivedNotifications);
        }
        if (deletedAuditLogs > 0) {
            deletedAuditLogsCounter.increment(deletedAuditLogs);
        }
        log.atInfo()
                .setMessage("swept expired credentials, processed outbox events, and aged records")
                .addKeyValue("deletedRefreshTokens", deletedTokens)
                .addKeyValue("deletedOtps", deletedOtps)
                .addKeyValue("deletedSentOutboxEvents", deletedSentOutbox)
                .addKeyValue("deletedFailedOutboxEvents", deletedFailedOutbox)
                .addKeyValue("deletedProcessedOutboxEvents", deletedProcessedOutbox)
                .addKeyValue("deletedArchivedNotifications", deletedArchivedNotifications)
                .addKeyValue("createdAuditPartitions", createdAuditPartitions)
                .addKeyValue("droppedAuditPartitions", droppedAuditPartitions)
                .addKeyValue("deletedAuditLogs", deletedAuditLogs)
                .log();
    }
}
