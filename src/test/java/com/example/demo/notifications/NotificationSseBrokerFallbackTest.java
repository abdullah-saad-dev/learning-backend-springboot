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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests verifying that {@link NotificationSseBroker} degrades gracefully
 * to local replica delivery and local connection-cap enforcement when Redis fails,
 * and reconciles live connections + sends {@code event: resync} upon recovery or
 * silent registry reset.
 */
class NotificationSseBrokerFallbackTest {

    private static final UUID ALICE = UUID.fromString("01f11600-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11600-0000-7000-8000-00000000b0b0");

    private SimpleMeterRegistry meterRegistry;
    private SseMetrics metrics;
    private List<RecordingSseEmitter> createdEmitters;
    private LocalSseEmitterStore localStore;
    private ToggleableConnectionRegistry registry;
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
        registry = new ToggleableConnectionRegistry();
        broker = new NotificationSseBroker(
                localStore,
                new FailingEventPublisher(),
                registry,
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

    @Test
    void reconcilesLiveConnectionsAndSendsResyncAfterOutageRecovers() {
        // Outage: tabs open locally during failure
        broker.subscribe(BOB);
        broker.subscribe(BOB);
        assertThat(registry.registeredIds).isEmpty();

        // Registry recovers
        registry.fail = false;
        registry.refreshResult = true;

        broker.sendHeartbeats();

        assertThat(registry.syncCalls).isEqualTo(1);
        assertThat(registry.registeredIds).hasSize(2);
        assertThat(meterRegistry.get("sse.redis.reconciliations").counter().count()).isEqualTo(1.0);
        for (RecordingSseEmitter emitter : createdEmitters) {
            assertThat(emitter.joined())
                    .contains("resync")
                    .contains("redis_recovered");
        }
    }

    @Test
    void reconcilesAndEvictsExcessConnectionsOnSilentRegistryReset() {
        registry.fail = false;
        broker.subscribe(BOB);
        broker.subscribe(BOB);
        String firstId = registry.registeredIds.getFirst();
        registry.registeredIds.clear();

        // Simulate silent Redis restart: refreshLeases returns false, re-registering 2nd tab evicts 1st
        registry.refreshResult = false;
        registry.evictOnSecondRegister = firstId;

        broker.sendHeartbeats();

        assertThat(registry.syncCalls).isEqualTo(1);
        assertThat(broker.activeConnectionCount(BOB)).isEqualTo(1);
        assertThat(createdEmitters.getFirst().completed).isTrue();
        assertThat(createdEmitters.getFirst().joined())
                .contains("replaced")
                .contains("max_connections_exceeded");
        assertThat(createdEmitters.get(1).joined())
                .contains("resync")
                .contains("redis_recovered");
        assertThat(meterRegistry.get("sse.redis.reconciliations").counter().count()).isEqualTo(1.0);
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

    private static final class ToggleableConnectionRegistry implements SseConnectionRegistry {
        boolean fail = true;
        boolean refreshResult = true;
        int syncCalls;
        String evictOnSecondRegister;
        final List<String> registeredIds = new ArrayList<>();

        @Override
        public List<String> register(UUID userId, String connectionId, int maxConnections) {
            if (fail) {
                throw new IllegalStateException("Redis unavailable");
            }
            registeredIds.add(connectionId);
            if (evictOnSecondRegister != null && registeredIds.size() == 2) {
                String victim = evictOnSecondRegister;
                evictOnSecondRegister = null;
                return List.of(victim);
            }
            return List.of();
        }

        @Override
        public boolean refreshLeases(Map<UUID, List<String>> activeConnectionsByUser) {
            if (fail) {
                throw new IllegalStateException("Redis unavailable");
            }
            return refreshResult;
        }

        @Override
        public void markSynchronized() {
            if (fail) {
                throw new IllegalStateException("Redis unavailable");
            }
            syncCalls++;
        }

        @Override
        public void unregister(UUID userId, String connectionId) {
            if (fail) {
                throw new IllegalStateException("Redis unavailable");
            }
        }

        @Override
        public void unregisterAll(Map<UUID, List<String>> connectionsByUser) {
            if (fail) {
                throw new IllegalStateException("Redis unavailable");
            }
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
