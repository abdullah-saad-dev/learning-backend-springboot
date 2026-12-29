package com.example.demo.outbox;

import com.example.demo.PostgresTestContainer;
import com.example.demo.outbox.port.OutboxEmailMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.main.allow-bean-definition-overriding=true",
        "app.outbox.kafka.retry.attempts=3",
        "app.outbox.kafka.retry.initial-delay-ms=100",
        "app.outbox.kafka.retry.multiplier=1.0",
        "app.outbox.kafka.retry.max-delay-ms=200"
})
@Import({PostgresTestContainer.class, KafkaOutboxIntegrationTest.RecordingMailConfig.class})
class KafkaOutboxIntegrationTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private ProcessedOutboxEventRepository processedOutboxEventRepository;
    @Autowired
    private OutboxMessagePublisher messagePublisher;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private RecordingMailSender recordingMailSender;
    @Autowired
    @Qualifier("outboxKafkaCircuitBreaker")
    private CircuitBreaker outboxKafkaCircuitBreaker;

    @BeforeEach
    void setUp() {
        outboxKafkaCircuitBreaker.reset();
        recordingMailSender.reset();
        jdbc.execute("truncate table processed_outbox_events, outbox_events cascade");
    }

    @AfterEach
    void tearDown() {
        outboxKafkaCircuitBreaker.reset();
        recordingMailSender.reset();
    }

    @Test
    void afterCommitFastPathDeliversViaKafkaMarksSentAndRecordsIdempotency() {
        double publishedBefore = meterRegistry.get("outbox.kafka.published").counter().count();
        double sentBefore = meterRegistry.get("notifications.email.sent").counter().count();

        UUID eventId = transactionTemplate.execute(status -> {
            OutboxEvent saved = outboxEventRepository.save(OutboxEvent.builder()
                    .aggregateType("TASK")
                    .aggregateId(UUID.randomUUID())
                    .eventType("EMAIL_NOTIFICATION")
                    .payload(Map.of(
                            "to", "fastpath@example.com",
                            "subject", "Fast path",
                            "body", "Delivered through Kafka!",
                            "notificationType", "task_assigned"
                    ))
                    .status(OutboxStatus.PENDING)
                    .attempts(0)
                    .nextAttemptAt(Instant.now())
                    .requestId("req-kafka-fast")
                    .createdAt(Instant.now())
                    .build());
            eventPublisher.publishEvent(new OutboxEventCreatedEvent(saved.getId()));
            return saved.getId();
        });

        awaitUntil(() -> recordingMailSender.countFor("fastpath@example.com") == 1, Duration.ofSeconds(15));
        awaitUntil(() -> outboxEventRepository.findById(eventId)
                .map(e -> e.getStatus() == OutboxStatus.SENT)
                .orElse(false), Duration.ofSeconds(10));

        assertThat(processedOutboxEventRepository.existsById(eventId)).isTrue();
        assertThat(meterRegistry.get("outbox.kafka.published").counter().count()).isGreaterThanOrEqualTo(publishedBefore + 1.0);
        assertThat(meterRegistry.get("notifications.email.sent").counter().count()).isGreaterThanOrEqualTo(sentBefore + 1.0);
    }

    @Test
    void duplicateMessageIsSkippedIdempotentlyViaProcessedOutboxEvents() {
        UUID eventId = UUID.randomUUID();
        OutboxEmailMessage msg = new OutboxEmailMessage(
                eventId, "TASK", UUID.randomUUID(),
                "dedupe@example.com", "Once only", "Should only arrive once",
                "task_assigned", "req-dedupe"
        );
        double dedupBefore = meterRegistry.get("notifications.email.deduplicated").counter().count();

        messagePublisher.publish(msg.toOutboxMessage());
        awaitUntil(() -> recordingMailSender.countFor("dedupe@example.com") == 1, Duration.ofSeconds(15));
        awaitUntil(() -> processedOutboxEventRepository.existsById(eventId), Duration.ofSeconds(5));

        messagePublisher.publish(msg.toOutboxMessage());
        awaitUntil(() -> meterRegistry.get("notifications.email.deduplicated").counter().count() >= dedupBefore + 1.0,
                Duration.ofSeconds(15));

        assertThat(recordingMailSender.countFor("dedupe@example.com")).isEqualTo(1);
    }

    @Test
    void poisonEmailRetriesNonBlockinglyToDltWhileHealthyEmailSucceeds() {
        recordingMailSender.failFor("poison@example.com");
        double dltBefore = meterRegistry.get("outbox.kafka.dlt").counter().count();
        double failuresBefore = meterRegistry.get("notifications.email.failures").counter().count();

        OutboxEmailMessage poison = new OutboxEmailMessage(
                UUID.randomUUID(), "TASK", UUID.randomUUID(),
                "poison@example.com", "Broken", "Will fail SMTP",
                "task_assigned", "req-poison"
        );
        OutboxEmailMessage healthy = new OutboxEmailMessage(
                UUID.randomUUID(), "TASK", UUID.randomUUID(),
                "healthy@example.com", "Works", "Not blocked by poison",
                "task_assigned", "req-healthy"
        );

        messagePublisher.publish(poison.toOutboxMessage());
        messagePublisher.publish(healthy.toOutboxMessage());

        awaitUntil(() -> recordingMailSender.countFor("healthy@example.com") == 1, Duration.ofSeconds(15));
        awaitUntil(() -> meterRegistry.get("outbox.kafka.dlt").counter().count() >= dltBefore + 1.0,
                Duration.ofSeconds(20));

        assertThat(meterRegistry.get("notifications.email.failures").counter().count())
                .isGreaterThanOrEqualTo(failuresBefore + 1.0);
        assertThat(recordingMailSender.countFor("poison@example.com")).isZero();
    }

    @Test
    void openCircuitBreakerShortCircuitsPublishAndReportsHealthZero() {
        outboxKafkaCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("outbox.kafka.health").gauge().value()).isEqualTo(0.0);

        OutboxEmailMessage msg = new OutboxEmailMessage(
                UUID.randomUUID(), "TASK", UUID.randomUUID(),
                "cb@example.com", "CB open", "Should fail fast",
                "task_assigned", "req-cb"
        );

        assertThatThrownBy(() -> messagePublisher.publish(msg.toOutboxMessage()))
                .isInstanceOf(CallNotPermittedException.class);
    }

    private static void awaitUntil(BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting condition", ex);
            }
        }
        throw new AssertionError("Condition was not met within " + timeout);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RecordingMailConfig {
        @Bean(name = "testMailSender")
        @Primary
        RecordingMailSender testMailSender() {
            return new RecordingMailSender();
        }
    }

    static class RecordingMailSender extends JavaMailSenderImpl {
        private final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();
        private final Set<String> failingRecipients = ConcurrentHashMap.newKeySet();

        void reset() {
            sent.clear();
            failingRecipients.clear();
        }

        void failFor(String email) {
            failingRecipients.add(email);
        }

        long countFor(String email) {
            return sent.stream()
                    .filter(m -> m.getTo() != null && List.of(m.getTo()).contains(email))
                    .count();
        }

        @Override
        public void send(SimpleMailMessage simpleMessage) {
            if (simpleMessage.getTo() != null) {
                for (String to : simpleMessage.getTo()) {
                    if (failingRecipients.contains(to)) {
                        throw new MailSendException("Simulated SMTP outage for " + to);
                    }
                }
            }
            sent.add(simpleMessage);
        }

        @Override
        public void send(SimpleMailMessage... simpleMessages) {
            for (SimpleMailMessage msg : simpleMessages) {
                send(msg);
            }
        }
    }
}
