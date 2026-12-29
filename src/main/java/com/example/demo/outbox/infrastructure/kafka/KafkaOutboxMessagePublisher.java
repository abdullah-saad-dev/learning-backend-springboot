package com.example.demo.outbox.infrastructure.kafka;

import com.example.demo.outbox.OutboxMetrics;
import com.example.demo.outbox.port.OutboxEmailMessage;
import com.example.demo.outbox.port.OutboxMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import com.example.demo.outbox.port.UserDeletedMessage;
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
 * Routes {@link OutboxMessage} envelopes by {@link OutboxMessage#eventType()} to their
 * dedicated Kafka topic, partitions by {@code aggregateId} for per-entity ordering,
 * and protects outbound sends with the {@code outbox-kafka} Resilience4j circuit breaker.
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
    public void publish(OutboxMessage message) {
        // Validate & route OUTSIDE the circuit breaker so malformed payloads never trip broker health.
        Route route = resolveRoute(message);
        String key = message.aggregateId() != null
                ? message.aggregateId().toString()
                : message.eventId().toString();
        long timeoutMs = Math.max(properties.sendTimeout().toMillis(), 500L);

        try {
            circuitBreaker.executeSupplier(() -> {
                try {
                    return kafkaTemplate.send(route.topic(), key, route.payload())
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
                    .addKeyValue("eventType", message.eventType())
                    .log();
            throw ex;
        } catch (RuntimeException ex) {
            metrics.recordKafkaPublishError();
            log.atWarn()
                    .setMessage("Failed to publish outbox event to Kafka; row will retry via relay")
                    .addKeyValue("eventId", message.eventId())
                    .addKeyValue("eventType", message.eventType())
                    .addKeyValue("topic", route.topic())
                    .setCause(ex)
                    .log();
            throw ex;
        }
    }

    private Route resolveRoute(OutboxMessage message) {
        if (message == null || message.eventId() == null) {
            throw new IllegalArgumentException("Outbox message and eventId are required");
        }
        String eventType = message.eventType();
        if (OutboxMessage.EVENT_EMAIL_NOTIFICATION.equals(eventType)) {
            OutboxEmailMessage email = OutboxEmailMessage.from(message);
            return new Route(properties.emailTopic(), objectMapper.writeValueAsString(email));
        }
        if (OutboxMessage.EVENT_USER_DELETED.equals(eventType)) {
            UserDeletedMessage deleted = UserDeletedMessage.from(message);
            return new Route(properties.userDeletedTopic(), objectMapper.writeValueAsString(deleted));
        }
        throw new IllegalArgumentException("Unsupported outbox eventType: " + eventType);
    }

    private record Route(String topic, String payload) {
    }
}
