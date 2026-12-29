package com.example.demo.audit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pre-registered in-memory Micrometer meters tracking {@code audit_logs} partition lifecycle
 * without executing database queries during Prometheus scrapes.
 */
@Component
public class AuditPartitionMetrics {

    private final Counter createdCounter;
    private final Counter droppedCounter;
    private final AtomicInteger activePartitionsGauge = new AtomicInteger(0);

    public AuditPartitionMetrics(MeterRegistry meterRegistry) {
        this.createdCounter = Counter.builder("audit.partitions.created")
                .description("Monthly audit_logs partitions created by AuditLogPartitionManager")
                .register(meterRegistry);
        this.droppedCounter = Counter.builder("audit.partitions.dropped")
                .description("Expired monthly audit_logs partitions dropped by AuditLogPartitionManager")
                .register(meterRegistry);
        Gauge.builder("audit.partitions.active", activePartitionsGauge, AtomicInteger::get)
                .description("Current number of monthly audit_logs child partitions")
                .register(meterRegistry);
    }

    public void recordCreated(int count) {
        if (count > 0) {
            createdCounter.increment(count);
        }
    }

    public void recordDropped(int count) {
        if (count > 0) {
            droppedCounter.increment(count);
        }
    }

    public void setActivePartitions(int count) {
        activePartitionsGauge.set(Math.max(count, 0));
    }
}
