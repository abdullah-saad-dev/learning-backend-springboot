package com.example.demo.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Centralizes registration and recording of outbox, email delivery, and Kafka
 * Micrometer metrics while preserving existing metric names.
 */
@Component
public class OutboxMetrics {

    private final MeterRegistry meterRegistry;
    private final Counter emailSentCounter;
    private final Counter emailRetriesCounter;
    private final Counter emailFailuresCounter;
    private final Counter poolRejectedCounter;
    private final Counter emailDeduplicatedCounter;
    private final Counter recoveredCounter;
    private final Counter kafkaPublishedCounter;
    private final Counter kafkaPublishErrorsCounter;
    private final Counter kafkaDltCounter;
    private final Counter userDeletedProcessedCounter;
    private final Counter userDeletedDeduplicatedCounter;
    private final Counter userDeletedRetriesCounter;
    private final Counter userDeletedFailuresCounter;

    public OutboxMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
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
        this.emailDeduplicatedCounter = Counter.builder("notifications.email.deduplicated")
                .description("Duplicate outbox email messages skipped via processed_outbox_events")
                .register(meterRegistry);
        this.recoveredCounter = Counter.builder("outbox.events.recovered")
                .description("Expired PROCESSING outbox events recovered back to PENDING")
                .register(meterRegistry);
        this.kafkaPublishedCounter = Counter.builder("outbox.kafka.published")
                .description("Outbox email events published to Kafka")
                .register(meterRegistry);
        this.kafkaPublishErrorsCounter = Counter.builder("outbox.kafka.publish.errors")
                .description("Errors publishing outbox email events to Kafka")
                .register(meterRegistry);
        this.kafkaDltCounter = Counter.builder("outbox.kafka.dlt")
                .description("Outbox messages routed to a Kafka dead-letter topic")
                .register(meterRegistry);
        this.userDeletedProcessedCounter = Counter.builder("auth.account.deleted.processed")
                .description("Async USER_DELETED cleanup events processed successfully")
                .register(meterRegistry);
        this.userDeletedDeduplicatedCounter = Counter.builder("auth.account.deleted.deduplicated")
                .description("Duplicate USER_DELETED events skipped via processed_outbox_events")
                .register(meterRegistry);
        this.userDeletedRetriesCounter = Counter.builder("auth.account.deleted.retries")
                .description("Async USER_DELETED consumer retry attempts")
                .register(meterRegistry);
        this.userDeletedFailuresCounter = Counter.builder("auth.account.deleted.failures")
                .description("Async USER_DELETED events permanently failed and routed to DLT")
                .register(meterRegistry);
    }

    public void registerKafkaHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("outbox.kafka.health", healthSupplier)
                .description("Current outbox Kafka broker health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordEmailSent() {
        emailSentCounter.increment();
    }

    public void recordEmailRetry() {
        emailRetriesCounter.increment();
    }

    public void recordEmailFailure() {
        emailFailuresCounter.increment();
    }

    public void recordPoolRejected() {
        poolRejectedCounter.increment();
    }

    public void recordEmailDeduplicated() {
        emailDeduplicatedCounter.increment();
    }

    public void recordRecovered(int count) {
        if (count > 0) {
            recoveredCounter.increment(count);
        }
    }

    public void recordKafkaPublished() {
        kafkaPublishedCounter.increment();
    }

    public void recordKafkaPublishError() {
        kafkaPublishErrorsCounter.increment();
    }

    public void recordKafkaDlt() {
        kafkaDltCounter.increment();
    }

    public void recordUserDeletedProcessed() {
        userDeletedProcessedCounter.increment();
    }

    public void recordUserDeletedDeduplicated() {
        userDeletedDeduplicatedCounter.increment();
    }

    public void recordUserDeletedRetry() {
        userDeletedRetriesCounter.increment();
    }

    public void recordUserDeletedFailure() {
        userDeletedFailuresCounter.increment();
    }
}
