package com.example.demo.outbox.infrastructure.kafka;

import com.example.demo.outbox.OutboxMetrics;
import com.example.demo.outbox.port.OutboxEmailMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Kafka adapter implementing {@link OutboxMessagePublisher}.
 * Serializes messages as JSON strings via Jackson 3, partitions by {@code aggregateId}
 * for per-entity ordering, and protects outbound sends with the {@code outbox-kafka}
 * Resilience4j circuit breaker.
 */
@Slf4j
@Component
public class KafkaOutboxMessagePublisher implements OutboxMessagePublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final OutboxKafkaProperties properties;
    private final OutboxMetrics metrics;
    private final CircuitBreaker circuitBreaker;

    public KafkaOutboxMessagePublisher(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            OutboxKafkaProperties properties,
            OutboxMetrics metrics,
            @Qualifier("outboxKafkaCircuitBreaker") CircuitBreaker circuitBreaker) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public void publish(OutboxEmailMessage message) {
        String key = message.aggregateId() != null
                ? message.aggregateId().toString()
                : message.eventId().toString();
        String payload = objectMapper.writeValueAsString(message);
        long timeoutMs = Math.max(properties.sendTimeout().toMillis(), 500L);

        try {
            circuitBreaker.executeSupplier(() -> {
                try {
                    return kafkaTemplate.send(properties.emailTopic(), key, payload)
                            .get(timeoutMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while publishing outbox event to Kafka", ex);
                } catch (ExecutionException | TimeoutException ex) {
                    throw new IllegalStateException("Failed to publish outbox event to Kafka", ex);
                }
            });
            metrics.recordKafkaPublished();
        } catch (CallNotPermittedException ex) {
            log.atDebug()
                    .setMessage("Skipping Kafka publish because outbox-kafka circuit breaker is open")
                    .addKeyValue("eventId", message.eventId())
                    .log();
            throw ex;
        } catch (RuntimeException ex) {
            metrics.recordKafkaPublishError();
            log.atWarn()
                    .setMessage("Failed to publish outbox event to Kafka; row will retry via relay")
                    .addKeyValue("eventId", message.eventId())
                    .addKeyValue("topic", properties.emailTopic())
                    .setCause(ex)
                    .log();
            throw ex;
        }
    }
}
