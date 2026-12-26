package com.example.demo.auth.service;

import com.example.demo.audit.AuditLogRepository;
import com.example.demo.auth.repository.EmailVerificationOtpRepository;
import com.example.demo.auth.repository.RefreshTokenRepository;
import com.example.demo.notifications.repository.NotificationRepository;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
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
    private final NotificationRepository notificationRepository;
    private final AuditLogRepository auditLogRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final Duration sentRetention;
    private final Duration failedRetention;
    private final Duration archivedNotificationsRetention;
    private final Duration auditLogsRetention;

    public SweepingService(RefreshTokenRepository refreshTokenRepository,
                           EmailVerificationOtpRepository otpRepository,
                           OutboxEventRepository outboxEventRepository,
                           NotificationRepository notificationRepository,
                           AuditLogRepository auditLogRepository,
                           JdbcTemplate jdbcTemplate,
                           Clock clock,
                           @Value("${app.outbox.sent-retention:24h}") Duration sentRetention,
                           @Value("${app.outbox.failed-retention:7d}") Duration failedRetention,
                           @Value("${app.retention.archived-notifications:90d}") Duration archivedNotificationsRetention,
                           @Value("${app.retention.audit-logs:180d}") Duration auditLogsRetention) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.otpRepository = otpRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.notificationRepository = notificationRepository;
        this.auditLogRepository = auditLogRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.sentRetention = sentRetention;
        this.failedRetention = failedRetention;
        this.archivedNotificationsRetention = archivedNotificationsRetention;
        this.auditLogsRetention = auditLogsRetention;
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
        int deletedArchivedNotifications = notificationRepository.deleteArchivedBefore(
                now.minus(archivedNotificationsRetention));
        int deletedAuditLogs = auditLogRepository.deleteCreatedBefore(
                now.minus(auditLogsRetention));
        log.atInfo()
                .setMessage("swept expired credentials, processed outbox events, and aged records")
                .addKeyValue("deletedRefreshTokens", deletedTokens)
                .addKeyValue("deletedOtps", deletedOtps)
                .addKeyValue("deletedSentOutboxEvents", deletedSentOutbox)
                .addKeyValue("deletedFailedOutboxEvents", deletedFailedOutbox)
                .addKeyValue("deletedArchivedNotifications", deletedArchivedNotifications)
                .addKeyValue("deletedAuditLogs", deletedAuditLogs)
                .log();
    }
}
