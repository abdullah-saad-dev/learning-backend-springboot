package com.example.demo.outbox.infrastructure.kafka;

import com.example.demo.outbox.OutboxMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.apache.kafka.clients.admin.AdminClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Non-fatal health indicator for Kafka-backed event-driven outbox delivery.
 * Reports {@code UP} when the broker responds and {@code outbox-kafka} circuit breaker
 * is {@code CLOSED}, otherwise {@code DEGRADED} (HTTP 200) indicating rows remain
 * safely {@code PENDING} in PostgreSQL until Kafka recovers.
 */
@Component("outboxKafkaHealthIndicator")
public class OutboxKafkaHealthIndicator implements HealthIndicator {

    private static final String STATUS_DEGRADED = "DEGRADED";

    private final KafkaAdmin kafkaAdmin;
    private final CircuitBreaker circuitBreaker;
    private final AtomicInteger healthyGauge = new AtomicInteger(1);

    public OutboxKafkaHealthIndicator(KafkaAdmin kafkaAdmin,
                                      @Qualifier("outboxKafkaCircuitBreaker") CircuitBreaker circuitBreaker,
                                      OutboxMetrics metrics) {
        this.kafkaAdmin = kafkaAdmin;
        this.circuitBreaker = circuitBreaker;
        metrics.registerKafkaHealthGauge(healthyGauge::get);
        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            CircuitBreaker.State toState = event.getStateTransition().getToState();
            healthyGauge.set(toState == CircuitBreaker.State.CLOSED ? 1 : 0);
        });
    }

    @Override
    public Health health() {
        CircuitBreaker.State state = circuitBreaker.getState();
        if (state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "outbox-pending")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Outbox Kafka circuit breaker is open; events stay PENDING in PostgreSQL")
                    .build();
        }
        Map<String, Object> adminProps = new HashMap<>(kafkaAdmin.getConfigurationProperties());
        adminProps.put("request.timeout.ms", 2000);
        adminProps.put("default.api.timeout.ms", 2000);
        try (AdminClient client = AdminClient.create(adminProps)) {
            String clusterId = client.describeCluster().clusterId().get(2, TimeUnit.SECONDS);
            if (state == CircuitBreaker.State.CLOSED) {
                healthyGauge.set(1);
                return Health.up()
                        .withDetail("mode", "kafka")
                        .withDetail("clusterId", clusterId != null ? clusterId : "unknown")
                        .withDetail("circuitState", state.name())
                        .build();
            }
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "outbox-pending")
                    .withDetail("circuitState", state.name())
                    .withDetail("reason", "Kafka reachable but circuit breaker is " + state.name())
                    .build();
        } catch (Exception ex) {
            healthyGauge.set(0);
            return Health.status(STATUS_DEGRADED)
                    .withDetail("mode", "outbox-pending")
                    .withDetail("circuitState", state.name())
                    .withDetail("error", ex.getClass().getSimpleName()
                            + (ex.getMessage() != null ? ": " + ex.getMessage() : ""))
                    .build();
        }
    }
}
