package com.example.demo.audit;

import com.example.demo.PostgresTestContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.relay-enabled=false")
@Import(PostgresTestContainer.class)
class AuditLogPartitionIntegrationTest {

    @Autowired
    private AuditLogPartitionManager partitionManager;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE TABLE audit_logs");
    }

    @Test
    void auditLogsTableIsRangePartitionedWithDefaultAndMonthlyPartitions() {
        String relkind = jdbc.queryForObject(
                "SELECT relkind::text FROM pg_class WHERE relname = 'audit_logs'", String.class);
        assertThat(relkind).isEqualTo("p");

        String defaultPartition = jdbc.queryForObject(
                "SELECT to_regclass('audit_logs_default')::text", String.class);
        assertThat(defaultPartition).isEqualTo("audit_logs_default");

        YearMonth currentMonth = YearMonth.now(ZoneOffset.UTC);
        List<String> partitions = partitionManager.listMonthlyPartitions();
        for (int offset = 0; offset <= 3; offset++) {
            YearMonth expected = currentMonth.plusMonths(offset);
            String expectedName = String.format("audit_logs_%04d_%02d", expected.getYear(), expected.getMonthValue());
            assertThat(partitions).contains(expectedName);
        }
    }

    @Test
    void insertsRouteIntoMatchingMonthlyPartitionAndProjectActivityReadsAcrossMonths() {
        YearMonth monthA = YearMonth.now(ZoneOffset.UTC);
        YearMonth monthB = monthA.plusMonths(1);
        partitionManager.ensurePartitionExists(monthA);
        partitionManager.ensurePartitionExists(monthB);

        UUID projectId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        Instant tsA = monthA.atDay(10).atTime(12, 0).toInstant(ZoneOffset.UTC);
        Instant tsB = monthB.atDay(10).atTime(12, 0).toInstant(ZoneOffset.UTC);

        AuditLog entryA = auditLogRepository.saveAndFlush(AuditLog.builder()
                .action("TASK_CREATED")
                .entityType("TASK")
                .entityId(UUID.randomUUID())
                .projectId(projectId)
                .actorId(actorId)
                .changes(Map.of("title", "In month A"))
                .createdAt(tsA)
                .build());
        AuditLog entryB = auditLogRepository.saveAndFlush(AuditLog.builder()
                .action("TASK_UPDATED")
                .entityType("TASK")
                .entityId(UUID.randomUUID())
                .projectId(projectId)
                .actorId(actorId)
                .changes(Map.of("title", "In month B"))
                .createdAt(tsB)
                .build());

        String expectedPartA = String.format("audit_logs_%04d_%02d", monthA.getYear(), monthA.getMonthValue());
        String expectedPartB = String.format("audit_logs_%04d_%02d", monthB.getYear(), monthB.getMonthValue());

        String tableA = jdbc.queryForObject(
                "SELECT tableoid::regclass::text FROM audit_logs WHERE id = ?", String.class, entryA.getId());
        String tableB = jdbc.queryForObject(
                "SELECT tableoid::regclass::text FROM audit_logs WHERE id = ?", String.class, entryB.getId());

        assertThat(tableA).isEqualTo(expectedPartA);
        assertThat(tableB).isEqualTo(expectedPartB);

        List<AuditLog> activity = auditLogRepository.findProjectActivity(projectId, PageRequest.of(0, 10));
        assertThat(activity).extracting(AuditLog::getId).containsExactly(entryB.getId(), entryA.getId());
    }

    @Test
    void ensurePartitionIsIdempotentAndDropExpiredDropsOnlyFullyExpiredMonths() {
        YearMonth expiredMonth = YearMonth.of(2020, 1);
        YearMonth boundaryMonth = YearMonth.of(2020, 2);
        String expiredName = "audit_logs_2020_01";
        String boundaryName = "audit_logs_2020_02";

        try {
            boolean created = partitionManager.ensurePartitionExists(expiredMonth);
            assertThat(created).isTrue();
            assertThat(partitionManager.ensurePartitionExists(expiredMonth)).isFalse();

            partitionManager.ensurePartitionExists(boundaryMonth);

            AuditLog oldRow = auditLogRepository.saveAndFlush(AuditLog.builder()
                    .action("TASK_CREATED")
                    .entityType("TASK")
                    .entityId(UUID.randomUUID())
                    .actorId(UUID.randomUUID())
                    .changes(Map.of("note", "expired month"))
                    .createdAt(Instant.parse("2020-01-15T12:00:00Z"))
                    .build());
            AuditLog boundaryRow = auditLogRepository.saveAndFlush(AuditLog.builder()
                    .action("TASK_CREATED")
                    .entityType("TASK")
                    .entityId(UUID.randomUUID())
                    .actorId(UUID.randomUUID())
                    .changes(Map.of("note", "boundary month"))
                    .createdAt(Instant.parse("2020-02-01T00:00:00Z"))
                    .build());

            // Cutoff equals 2020-02-01T00:00:00Z: 2020_01 ended exactly at cutoff (drop),
            // while 2020_02 extends past cutoff (keep).
            int dropped = partitionManager.dropExpiredPartitions(Instant.parse("2020-02-01T00:00:00Z"));
            assertThat(dropped).isEqualTo(1);

            assertThat(jdbc.queryForObject("SELECT to_regclass(?)::text", String.class, expiredName)).isNull();
            assertThat(jdbc.queryForObject("SELECT to_regclass(?)::text", String.class, boundaryName)).isEqualTo(boundaryName);
            assertThat(jdbc.queryForObject("SELECT to_regclass('audit_logs_default')::text", String.class))
                    .isEqualTo("audit_logs_default");
            assertThat(auditLogRepository.findById(oldRow.getId())).isEmpty();
            assertThat(auditLogRepository.findById(boundaryRow.getId())).isPresent();
        } finally {
            jdbc.execute("DROP TABLE IF EXISTS " + expiredName);
            jdbc.execute("DROP TABLE IF EXISTS " + boundaryName);
            partitionManager.refreshActivePartitionCount();
        }
    }
}
