package com.example.demo.outbox.port;

/**
 * Narrow outbound port for publishing committed outbox events to a message broker
 * (Kafka today, AWS SQS/SNS later) without coupling core services to broker SDKs.
 * <p>
 * Contract:
 * <ul>
 *   <li>Implementations route messages by {@link OutboxMessage#eventType()}.</li>
 *   <li>Unsupported or malformed envelopes throw {@link IllegalArgumentException} so
 *       {@code OutboxRelayService} marks them {@code FAILED} immediately without retrying.</li>
 *   <li>Transport failures throw a runtime exception so {@code OutboxRelayService} uniformly
 *       leaves the outbox row {@code PENDING} with exponential backoff.</li>
 * </ul>
 */
public interface OutboxMessagePublisher {

    void publish(OutboxMessage message);
}
