package com.example.demo.notifications.service;

import com.example.demo.notifications.dto.NotificationReplayResult;
import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.dto.TaskCommentEventPayload;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.TaskCommentPushEvent;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory SSE broker mapping authenticated users to their open notification streams.
 * Delivers {@link NotificationPushEvent} strictly after database commit so rolled-back
 * writes never leak to connected clients.
 */
@Slf4j
@Component
public class NotificationSseBroker {

    @Value("${app.sse.emitter-timeout-ms:1800000}")
    private long emitterTimeoutMs = 1_800_000L;

    @Value("${app.sse.max-connections-per-user:3}")
    private int maxConnectionsPerUser = 3;

    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByUser = new ConcurrentHashMap<>();
    private final Counter evictedCounter;
    private final Counter sendErrorCounter;
    private final Counter replayDeliveredCounter;
    private final Counter replayResyncCounter;

    public NotificationSseBroker(MeterRegistry meterRegistry) {
        Gauge.builder("sse.emitters.active", emittersByUser,
                        map -> map.values().stream().mapToInt(List::size).sum())
                .description("Current number of open SSE notification streams")
                .register(meterRegistry);
        Gauge.builder("sse.emitters.users.active", emittersByUser, Map::size)
                .description("Current number of distinct users with active SSE streams")
                .register(meterRegistry);
        this.evictedCounter = Counter.builder("sse.emitters.evicted")
                .description("SSE streams evicted due to per-user connection cap")
                .register(meterRegistry);
        this.sendErrorCounter = Counter.builder("sse.emitters.send.errors")
                .description("Failed SSE sends that dropped a disconnected emitter")
                .register(meterRegistry);
        this.replayDeliveredCounter = Counter.builder("sse.replays")
                .tag("outcome", "replayed")
                .description("SSE reconnects that replayed missed notifications")
                .register(meterRegistry);
        this.replayResyncCounter = Counter.builder("sse.replays")
                .tag("outcome", "resync")
                .description("SSE reconnects that required a full client resync")
                .register(meterRegistry);
    }

    public SseEmitter subscribe(UUID userId) {
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        Runnable cleanup = () -> removeEmitter(userId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        int cap = Math.max(maxConnectionsPerUser, 1);
        List<SseEmitter> evicted = new ArrayList<>();
        emittersByUser.compute(userId, (key, existing) -> {
            CopyOnWriteArrayList<SseEmitter> list = existing != null ? existing : new CopyOnWriteArrayList<>();
            list.add(emitter);
            while (list.size() > cap) {
                evicted.add(list.removeFirst());
            }
            return list;
        });

        // Perform network I/O outside ConcurrentHashMap.compute so bucket locks are never held.
        for (SseEmitter old : evicted) {
            evictEmitter(userId, old);
        }

        try {
            emitter.send(SseEmitter.event().name("connected").data("ok"));
        } catch (IOException | IllegalStateException ex) {
            sendErrorCounter.increment();
            removeEmitter(userId, emitter);
        }
        return emitter;
    }

    /**
     * Replays missed notifications after a reconnect, or signals {@code resync} when the
     * anchor ID is invalid/unknown/archived or more than {@code app.sse.replay-max-events}
     * notifications were missed.
     */
    public void deliverReplay(UUID userId, SseEmitter emitter, NotificationReplayResult replay) {
        if (emitter == null || replay == null) {
            return;
        }
        try {
            if (replay.resyncRequired()) {
                replayResyncCounter.increment();
                emitter.send(SseEmitter.event()
                        .name("resync")
                        .data(Map.of("reason", replay.resyncReason() != null ? replay.resyncReason() : "resync_required")));
                return;
            }
            for (NotificationResponse payload : replay.notifications()) {
                emitter.send(SseEmitter.event()
                        .id(payload.id() != null ? payload.id().toString() : "")
                        .name("notification")
                        .data(payload));
            }
            if (!replay.notifications().isEmpty()) {
                replayDeliveredCounter.increment();
            }
        } catch (IOException | IllegalStateException ex) {
            sendErrorCounter.increment();
            log.atDebug()
                    .setMessage("removing disconnected sse emitter during replay")
                    .addKeyValue("recipientId", userId)
                    .log();
            removeEmitter(userId, emitter);
        }
    }

    private void evictEmitter(UUID userId, SseEmitter old) {
        evictedCounter.increment();
        try {
            old.send(SseEmitter.event()
                    .name("replaced")
                    .data(Map.of("reason", "max_connections_exceeded")));
        } catch (IOException | IllegalStateException ex) {
            log.atDebug()
                    .setMessage("evicted sse emitter already disconnected")
                    .addKeyValue("userId", userId)
                    .log();
        } finally {
            try {
                old.complete();
            } catch (IllegalStateException ignored) {
                // Already completed by container or client disconnect
            }
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationPush(NotificationPushEvent event) {
        if (event == null || event.recipientId() == null || event.payload() == null) {
            return;
        }
        List<SseEmitter> emitters = emittersByUser.get(event.recipientId());
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        NotificationResponse payload = event.payload();
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .id(payload.id() != null ? payload.id().toString() : "")
                        .name("notification")
                        .data(payload));
            } catch (IOException | IllegalStateException ex) {
                sendErrorCounter.increment();
                log.atDebug()
                        .setMessage("removing disconnected sse emitter")
                        .addKeyValue("recipientId", event.recipientId())
                        .log();
                removeEmitter(event.recipientId(), emitter);
            }
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskCommentPush(TaskCommentPushEvent event) {
        if (event == null || event.recipientIds() == null || event.payload() == null) {
            return;
        }
        TaskCommentEventPayload payload = event.payload();
        for (UUID recipientId : event.recipientIds()) {
            List<SseEmitter> emitters = emittersByUser.get(recipientId);
            if (emitters == null || emitters.isEmpty()) {
                continue;
            }
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event()
                            .name("task_comment")
                            .data(payload));
                } catch (IOException | IllegalStateException ex) {
                    sendErrorCounter.increment();
                    log.atDebug()
                            .setMessage("removing disconnected sse emitter")
                            .addKeyValue("recipientId", recipientId)
                            .log();
                    removeEmitter(recipientId, emitter);
                }
            }
        }
    }

    @Scheduled(fixedRateString = "${app.sse.heartbeat-interval-ms:25000}")
    public void sendHeartbeats() {
        for (Map.Entry<UUID, CopyOnWriteArrayList<SseEmitter>> entry : emittersByUser.entrySet()) {
            UUID userId = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                } catch (IOException | IllegalStateException ex) {
                    sendErrorCounter.increment();
                    removeEmitter(userId, emitter);
                }
            }
        }
    }

    public void remove(UUID userId, SseEmitter emitter) {
        removeEmitter(userId, emitter);
    }

    public int activeConnectionCount(UUID userId) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByUser.get(userId);
        return list != null ? list.size() : 0;
    }

    public void closeAll() {
        List<SseEmitter> toClose = new ArrayList<>();
        for (CopyOnWriteArrayList<SseEmitter> list : emittersByUser.values()) {
            toClose.addAll(list);
        }
        emittersByUser.clear();
        for (SseEmitter emitter : toClose) {
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Already completed
            }
        }
    }

    private void removeEmitter(UUID userId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByUser.get(userId);
        if (list == null) {
            return;
        }
        list.remove(emitter);
        if (list.isEmpty()) {
            emittersByUser.remove(userId, list);
        }
    }
}
