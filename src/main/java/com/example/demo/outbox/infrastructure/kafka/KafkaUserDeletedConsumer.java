package com.example.demo.outbox.infrastructure.kafka;

import com.example.demo.auth.deletion.AccountDeletionCleanupService;
import com.example.demo.outbox.OutboxMetrics;
import com.example.demo.outbox.port.UserDeletedMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.BackOff;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.RetryTopicHeaders;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Kafka consumer processing asynchronous {@code USER_DELETED} cleanup events through
 * {@link AccountDeletionCleanupService}. Transient S3/MinIO or Redis outages move to
 * non-blocking retry topics with exponential backoff, routing exhausted or malformed
 * messages to {@code managable.users.deleted-dlt}.
 */
@Slf4j
@Component
public class KafkaUserDeletedConsumer {

    private final AccountDeletionCleanupService cleanupService;
    private final ObjectMapper objectMapper;
    private final OutboxMetrics metrics;

    public KafkaUserDeletedConsumer(AccountDeletionCleanupService cleanupService,
                                    ObjectMapper objectMapper,
                                    OutboxMetrics metrics) {
        this.cleanupService = cleanupService;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    @RetryableTopic(
            attempts = "${app.outbox.kafka.retry.attempts:4}",
            backOff = @BackOff(
                    delayString = "${app.outbox.kafka.retry.initial-delay-ms:30000}",
                    multiplierString = "${app.outbox.kafka.retry.multiplier:4.0}",
                    maxDelayString = "${app.outbox.kafka.retry.max-delay-ms:600000}"
            ),
            dltTopicSuffix = "-dlt",
            autoCreateTopics = "true",
            numPartitions = "${app.outbox.kafka.partitions:3}",
            replicationFactor = "1",
            exclude = {IllegalArgumentException.class}
    )
    @KafkaListener(
            topics = "${app.outbox.kafka.user-deleted-topic:managable.users.deleted}",
            groupId = "${app.outbox.kafka.user-deleted-consumer-group:managable-account-cleanup-workers}"
    )
    public void consume(
            String payload,
            @Header(name = RetryTopicHeaders.DEFAULT_HEADER_ATTEMPTS, required = false) Integer attempt) {
        if (attempt != null && attempt > 1) {
            metrics.recordUserDeletedRetry();
        }
        UserDeletedMessage message = parseMessage(payload);
        cleanupService.processIdempotently(message);
    }

    @DltHandler
    public void handleDlt(
            String payload,
            @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String errorMessage) {
        metrics.recordUserDeletedFailure();
        metrics.recordKafkaDlt();
        log.atError()
                .setMessage("USER_DELETED event routed to Kafka dead-letter topic")
                .addKeyValue("topic", topic)
                .addKeyValue("error", errorMessage)
                .addKeyValue("payloadLength", payload != null ? payload.length() : 0)
                .log();
    }

    private UserDeletedMessage parseMessage(String payload) {
        try {
            return objectMapper.readValue(payload, UserDeletedMessage.class);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Malformed USER_DELETED JSON payload", ex);
        }
    }
}
