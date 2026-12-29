package com.example.demo.outbox.infrastructure.kafka;

import com.example.demo.outbox.EmailDeliveryService;
import com.example.demo.outbox.OutboxMetrics;
import com.example.demo.outbox.port.OutboxEmailMessage;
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
 * Kafka consumer delivering outbox notification emails through the broker-agnostic
 * {@link EmailDeliveryService}. Uses Spring Kafka non-blocking retry topics with
 * exponential backoff so a single failing recipient never stalls other users' emails,
 * routing exhausted or malformed messages to {@code managable.outbox.emails-dlt}.
 */
@Slf4j
@Component
public class KafkaEmailNotificationConsumer {

    private final EmailDeliveryService emailDeliveryService;
    private final ObjectMapper objectMapper;
    private final OutboxMetrics metrics;

    public KafkaEmailNotificationConsumer(EmailDeliveryService emailDeliveryService,
                                          ObjectMapper objectMapper,
                                          OutboxMetrics metrics) {
        this.emailDeliveryService = emailDeliveryService;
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
            topics = "${app.outbox.kafka.email-topic:managable.outbox.emails}",
            groupId = "${app.outbox.kafka.consumer-group:managable-email-workers}"
    )
    public void consume(
            String payload,
            @Header(name = RetryTopicHeaders.DEFAULT_HEADER_ATTEMPTS, required = false) Integer attempt) {
        if (attempt != null && attempt > 1) {
            metrics.recordEmailRetry();
        }
        OutboxEmailMessage message = parseMessage(payload);
        emailDeliveryService.deliverIdempotently(message);
    }

    @DltHandler
    public void handleDlt(
            String payload,
            @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String errorMessage) {
        metrics.recordEmailFailure();
        metrics.recordKafkaDlt();
        log.atError()
                .setMessage("outbox email message routed to Kafka dead-letter topic")
                .addKeyValue("topic", topic)
                .addKeyValue("error", errorMessage)
                .addKeyValue("payloadLength", payload != null ? payload.length() : 0)
                .log();
    }

    private OutboxEmailMessage parseMessage(String payload) {
        try {
            return objectMapper.readValue(payload, OutboxEmailMessage.class);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Malformed outbox email JSON payload", ex);
        }
    }
}
