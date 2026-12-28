package com.example.demo.notifications;

import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.dto.TaskCommentEventPayload;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.service.NotificationSseBroker;
import com.example.demo.notifications.sse.LocalSseEmitterStore;
import com.example.demo.notifications.sse.SseMetrics;
import com.example.demo.notifications.sse.port.SseConnectionRegistry;
import com.example.demo.notifications.sse.port.SseEventPublisher;
import com.example.demo.tasks.dtos.TaskCommentResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests verifying that {@link NotificationSseBroker} degrades gracefully
 * to local replica delivery and local connection-cap enforcement when Redis fails.
 */
class NotificationSseBrokerFallbackTest {

    private static final UUID ALICE = UUID.fromString("01f11600-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11600-0000-7000-8000-00000000b0b0");

    private SimpleMeterRegistry meterRegistry;
    private SseMetrics metrics;
    private List<RecordingSseEmitter> createdEmitters;
    private LocalSseEmitterStore localStore;
    private NotificationSseBroker broker;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        metrics = new SseMetrics(meterRegistry);
        createdEmitters = new CopyOnWriteArrayList<>();
        localStore = new LocalSseEmitterStore(metrics, timeout -> {
            RecordingSseEmitter emitter = new RecordingSseEmitter(timeout);
            createdEmitters.add(emitter);
            return emitter;
        });
        broker = new NotificationSseBroker(
                localStore,
                new FailingEventPublisher(),
                new FailingConnectionRegistry(),
                metrics
        );
    }

    @Test
    void notificationPushFallsBackToLocalDeliveryWhenPublisherFails() {
        broker.subscribe(BOB);
        RecordingSseEmitter emitter = createdEmitters.getFirst();

        NotificationResponse payload = new NotificationResponse(
                UUID.randomUUID(),
                NotificationType.TASK_ASSIGNED,
                "Fallback notification",
                "Redis down",
                ALICE,
                "Alice",
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                false,
                null,
                Instant.now()
        );
        broker.onNotificationPush(new NotificationPushEvent(BOB, payload));

        assertThat(emitter.joined())
                .contains("notification")
                .contains("Fallback notification");
    }

    @Test
    void taskCommentPushFallsBackToLocalDeliveryWhenPublisherFails() {
        broker.subscribe(BOB);
        RecordingSseEmitter emitter = createdEmitters.getFirst();

        UUID taskId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        TaskCommentEventPayload payload = new TaskCommentEventPayload(
                "created",
                taskId,
                commentId,
                new TaskCommentResponse(commentId, taskId, ALICE, "Alice", null, "Fallback comment", Instant.now(), Instant.now())
        );
        broker.onTaskCommentPush(new TaskCommentPushEvent(Set.of(BOB), payload));

        assertThat(emitter.joined())
                .contains("task_comment")
                .contains("Fallback comment");
    }

    @Test
    void subscribeFallsBackToLocalThreeTabCapAndCountsRegistryErrorWhenRegistryFails() {
        broker.subscribe(BOB);
        broker.subscribe(BOB);
        broker.subscribe(BOB);
        broker.subscribe(BOB);

        assertThat(broker.activeConnectionCount(BOB)).isEqualTo(3);
        assertThat(createdEmitters.getFirst().completed).isTrue();
        assertThat(createdEmitters.getFirst().joined())
                .contains("replaced")
                .contains("max_connections_exceeded");
        assertThat(meterRegistry.get("sse.redis.registry.errors").counter().count()).isEqualTo(4.0);
        assertThat(meterRegistry.get("sse.emitters.evicted").counter().count()).isEqualTo(1.0);
    }

    private static final class FailingEventPublisher implements SseEventPublisher {
        @Override
        public void publishNotification(NotificationPushEvent event) {
            throw new IllegalStateException("Redis unavailable");
        }

        @Override
        public void publishTaskComment(TaskCommentPushEvent event) {
            throw new IllegalStateException("Redis unavailable");
        }

        @Override
        public void publishEviction(SseEvictionMessage message) {
            throw new IllegalStateException("Redis unavailable");
        }
    }

    private static final class FailingConnectionRegistry implements SseConnectionRegistry {
        @Override
        public List<String> register(UUID userId, String connectionId, int maxConnections) {
            throw new IllegalStateException("Redis unavailable");
        }

        @Override
        public void refreshLeases(Map<UUID, List<String>> activeConnectionsByUser) {
            throw new IllegalStateException("Redis unavailable");
        }

        @Override
        public void unregister(UUID userId, String connectionId) {
            throw new IllegalStateException("Redis unavailable");
        }

        @Override
        public void unregisterAll(Map<UUID, List<String>> connectionsByUser) {
            throw new IllegalStateException("Redis unavailable");
        }
    }

    static final class RecordingSseEmitter extends SseEmitter {
        final List<String> frames = new CopyOnWriteArrayList<>();
        volatile boolean completed;

        RecordingSseEmitter(long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) {
            StringBuilder sb = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                sb.append(part.getData());
            }
            frames.add(sb.toString());
        }

        @Override
        public void complete() {
            completed = true;
        }

        String joined() {
            return String.join("\n", frames);
        }
    }
}
