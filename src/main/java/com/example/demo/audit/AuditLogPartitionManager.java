package com.example.demo.audit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages the lifecycle of monthly PostgreSQL range partitions on {@code audit_logs}:
 * pre-creates upcoming monthly partitions on startup and during nightly maintenance,
 * and drops fully expired monthly partitions in O(1) metadata time.
 * <p>
 * Partition names are strictly formatted from {@link YearMonth} and validated against
 * {@link #MONTHLY_PARTITION_PATTERN} before any DDL execution; {@code audit_logs_default}
 * is never dropped.
 */
@Slf4j
@Component
public class AuditLogPartitionManager {

    private static final long PARTITION_LOCK_KEY = 424243L;
    private static final Pattern MONTHLY_PARTITION_PATTERN = Pattern.compile("^audit_logs_(\\d{4})_(\\d{2})$");

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final AuditPartitionProperties properties;
    private final AuditPartitionMetrics metrics;

    public AuditLogPartitionManager(JdbcTemplate jdbcTemplate,
                                    TransactionTemplate transactionTemplate,
                                    Clock clock,
                                    AuditPartitionProperties properties,
                                    AuditPartitionMetrics metrics) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.properties = properties;
        this.metrics = metrics;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!properties.enabled()) {
            refreshActivePartitionCount();
            return;
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Boolean acquired = jdbcTemplate.queryForObject(
                        "SELECT pg_try_advisory_xact_lock(?)", Boolean.class, PARTITION_LOCK_KEY);
                if (Boolean.TRUE.equals(acquired)) {
                    ensureUpcomingPartitions(clock.instant());
                } else {
                    log.debug("skipping startup audit partition check; another replica holds the lock");
                    refreshActivePartitionCount();
                }
            });
        } catch (DataAccessException ex) {
            log.warn("startup audit partition check failed; audit_logs_default remains active as safety net", ex);
        }
    }

    /**
     * Ensures monthly partitions exist from the month of {@code referenceTime} through
     * {@code monthsAhead} months in the future (UTC boundaries).
     */
    public int ensureUpcomingPartitions(Instant referenceTime) {
        if (!properties.enabled()) {
            refreshActivePartitionCount();
            return 0;
        }
        YearMonth baseMonth = YearMonth.from(referenceTime.atOffset(ZoneOffset.UTC));
        int created = 0;
        for (int offset = 0; offset <= properties.monthsAhead(); offset++) {
            if (ensurePartitionExists(baseMonth.plusMonths(offset))) {
                created++;
            }
        }
        if (created > 0) {
            metrics.recordCreated(created);
        }
        refreshActivePartitionCount();
        return created;
    }

    /**
     * Creates a single monthly partition {@code audit_logs_YYYY_MM} if it does not yet exist.
     * Returns {@code true} only when a new partition was created.
     */
    public boolean ensurePartitionExists(YearMonth yearMonth) {
        String name = formatPartitionName(yearMonth);
        String existing = jdbcTemplate.queryForObject("SELECT to_regclass(?)", String.class, name);
        if (existing != null) {
            return false;
        }
        Instant start = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        String ddl = "CREATE TABLE IF NOT EXISTS " + name
                + " PARTITION OF audit_logs FOR VALUES FROM ('" + start + "') TO ('" + end + "')";
        try {
            jdbcTemplate.execute(ddl);
            log.atInfo()
                    .setMessage("created audit_logs monthly partition")
                    .addKeyValue("partition", name)
                    .addKeyValue("from", start)
                    .addKeyValue("to", end)
                    .log();
            return true;
        } catch (DataAccessException ex) {
            log.atWarn()
                    .setMessage("could not create audit_logs monthly partition")
                    .addKeyValue("partition", name)
                    .setCause(ex)
                    .log();
            return false;
        }
    }

    /**
     * Drops every monthly child partition whose entire UTC calendar month ends at or before
     * {@code cutoff}. Leaves partially expired boundary months and {@code audit_logs_default}
     * intact so the caller can prune individual rows safely.
     */
    public int dropExpiredPartitions(Instant cutoff) {
        if (!properties.enabled()) {
            refreshActivePartitionCount();
            return 0;
        }
        int dropped = 0;
        for (String partitionName : listMonthlyPartitions()) {
            Matcher matcher = MONTHLY_PARTITION_PATTERN.matcher(partitionName);
            if (!matcher.matches()) {
                continue;
            }
            int year = Integer.parseInt(matcher.group(1));
            int month = Integer.parseInt(matcher.group(2));
            YearMonth ym = YearMonth.of(year, month);
            Instant upperBound = ym.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (!upperBound.isAfter(cutoff)) {
                jdbcTemplate.execute("DROP TABLE IF EXISTS " + partitionName);
                dropped++;
                log.atInfo()
                        .setMessage("dropped expired audit_logs monthly partition")
                        .addKeyValue("partition", partitionName)
                        .addKeyValue("upperBound", upperBound)
                        .addKeyValue("cutoff", cutoff)
                        .log();
            }
        }
        if (dropped > 0) {
            metrics.recordDropped(dropped);
        }
        refreshActivePartitionCount();
        return dropped;
    }

    /**
     * Returns all monthly child partition names matching {@code audit_logs_YYYY_MM}, sorted ascending.
     */
    public List<String> listMonthlyPartitions() {
        List<String> children = jdbcTemplate.queryForList("""
                SELECT c.relname
                  FROM pg_inherits i
                  JOIN pg_class parent ON parent.oid = i.inhparent
                  JOIN pg_class c ON c.oid = i.inhrelid
                 WHERE parent.relname = 'audit_logs'
                   AND c.relkind = 'r'
                 ORDER BY c.relname
                """, String.class);
        return children.stream()
                .filter(name -> MONTHLY_PARTITION_PATTERN.matcher(name).matches())
                .toList();
    }

    public int refreshActivePartitionCount() {
        int count = listMonthlyPartitions().size();
        metrics.setActivePartitions(count);
        return count;
    }

    private static String formatPartitionName(YearMonth yearMonth) {
        String name = String.format("audit_logs_%04d_%02d", yearMonth.getYear(), yearMonth.getMonthValue());
        if (!MONTHLY_PARTITION_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid partition name: " + name);
        }
        return name;
    }
}
