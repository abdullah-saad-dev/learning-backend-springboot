package com.example.demo.notifications;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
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

    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByUser = new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID userId) {
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        emittersByUser.computeIfAbsent(userId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);

        Runnable cleanup = () -> removeEmitter(userId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event().name("connected").data("ok"));
        } catch (IOException | IllegalStateException ex) {
            removeEmitter(userId, emitter);
        }
        return emitter;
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
                    removeEmitter(userId, emitter);
                }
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
