package com.example.demo.outbox.port;

/**
 * Narrow outbound port for publishing committed outbox email jobs to a message broker
 * (Kafka today, AWS SQS/SNS later) without coupling core services to broker SDKs.
 * <p>
 * Contract: implementations throw a runtime exception on transport failure so
 * {@code OutboxRelayService} uniformly leaves the outbox row {@code PENDING} with backoff.
 */
public interface OutboxMessagePublisher {

    void publish(OutboxEmailMessage message);
}
