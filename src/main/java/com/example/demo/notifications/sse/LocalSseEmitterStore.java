package com.example.demo.notifications.sse;

import com.example.demo.notifications.dto.NotificationReplayResult;
import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.dto.TaskCommentEventPayload;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.sse.port.SseLocalDelivery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;

/**
 * Single-responsibility store managing only this JVM replica's open {@link SseEmitter}s,
 * local frame delivery, eviction, and dead-emitter cleanup. Contains no Redis, transaction,
 * or scheduling logic.
 */
@Slf4j
@Component
public class LocalSseEmitterStore implements SseLocalDelivery {

    private final Map<UUID, CopyOnWriteArrayList<EmitterEntry>> emittersByUser = new ConcurrentHashMap<>();
    private final Map<String, EmitterHandle> emittersByConnectionId = new ConcurrentHashMap<>();
    private final SseMetrics metrics;
    private final LongFunction<SseEmitter> emitterFactory;

    @Autowired
    public LocalSseEmitterStore(SseMetrics metrics) {
        this(metrics, SseEmitter::new);
    }

    public LocalSseEmitterStore(SseMetrics metrics, LongFunction<SseEmitter> emitterFactory) {
        this.metrics = metrics;
        this.emitterFactory = emitterFactory;
        metrics.registerEmitterGauges(
                () -> emittersByConnectionId.size(),
                emittersByUser::size
        );
    }

    public RegisteredEmitter open(UUID userId, long timeoutMs, BiConsumer<UUID, String> onRemoved) {
        String connectionId = UUID.randomUUID().toString();
        SseEmitter emitter = emitterFactory.apply(timeoutMs);
        EmitterEntry entry = new EmitterEntry(connectionId, emitter);
        EmitterHandle handle = new EmitterHandle(userId, entry);

        Runnable cleanup = () -> {
            if (removeEntry(userId, entry)) {
                onRemoved.accept(userId, connectionId);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        emittersByConnectionId.put(connectionId, handle);
        emittersByUser.compute(userId, (key, existing) -> {
            CopyOnWriteArrayList<EmitterEntry> list = existing != null ? existing : new CopyOnWriteArrayList<>();
            list.add(entry);
            return list;
        });

        return new RegisteredEmitter(connectionId, emitter);
    }

    public boolean sendConnected(UUID userId, String connectionId, SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event().name("connected").data("ok"));
            return true;
        } catch (IOException | IllegalStateException ex) {
            metrics.recordSendError();
            removeByConnectionId(connectionId);
            return false;
        }
    }

    public void deliverReplay(UUID userId, SseEmitter emitter, NotificationReplayResult replay,
                              BiConsumer<UUID, String> onRemoved) {
        if (emitter == null || replay == null) {
            return;
        }
        try {
            if (replay.resyncRequired()) {
                metrics.recordReplayResync();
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
                metrics.recordReplayDelivered();
            }
        } catch (IOException | IllegalStateException ex) {
            metrics.recordSendError();
            log.atDebug()
                    .setMessage("removing disconnected sse emitter during replay")
                    .addKeyValue("recipientId", userId)
                    .log();
            String removedId = removeByEmitter(userId, emitter);
            if (removedId != null) {
                onRemoved.accept(userId, removedId);
            }
        }
    }

    @Override
    public void deliverNotification(NotificationPushEvent event) {
        if (event == null || event.recipientId() == null || event.payload() == null) {
            return;
        }
        List<EmitterEntry> entries = emittersByUser.get(event.recipientId());
        if (entries == null || entries.isEmpty()) {
            return;
        }
        NotificationResponse payload = event.payload();
        for (EmitterEntry entry : entries) {
            try {
                entry.emitter().send(SseEmitter.event()
                        .id(payload.id() != null ? payload.id().toString() : "")
                        .name("notification")
                        .data(payload));
            } catch (IOException | IllegalStateException ex) {
                metrics.recordSendError();
                log.atDebug()
                        .setMessage("removing disconnected sse emitter")
                        .addKeyValue("recipientId", event.recipientId())
                        .log();
                removeEntry(event.recipientId(), entry);
            }
        }
    }

    @Override
    public void deliverTaskComment(TaskCommentPushEvent event) {
        if (event == null || event.recipientIds() == null || event.payload() == null) {
            return;
        }
        TaskCommentEventPayload payload = event.payload();
        for (UUID recipientId : event.recipientIds()) {
            List<EmitterEntry> entries = emittersByUser.get(recipientId);
            if (entries == null || entries.isEmpty()) {
                continue;
            }
            for (EmitterEntry entry : entries) {
                try {
                    entry.emitter().send(SseEmitter.event()
                            .name("task_comment")
                            .data(payload));
                } catch (IOException | IllegalStateException ex) {
                    metrics.recordSendError();
                    log.atDebug()
                            .setMessage("removing disconnected sse emitter")
                            .addKeyValue("recipientId", recipientId)
                            .log();
                    removeEntry(recipientId, entry);
                }
            }
        }
    }

    @Override
    public boolean evictConnection(UUID userId, String connectionId, String reason) {
        EmitterHandle handle = removeByConnectionId(connectionId);
        if (handle == null) {
            return false;
        }
        evictEmitter(handle.userId(), handle.entry().emitter(), reason);
        return true;
    }

    /**
     * Local cap fallback used when the global Redis registry is temporarily unreachable.
     */
    public void enforceLocalCap(UUID userId, int cap) {
        List<EmitterEntry> evicted = new ArrayList<>();
        emittersByUser.computeIfPresent(userId, (key, list) -> {
            while (list.size() > cap) {
                EmitterEntry oldest = list.removeFirst();
                emittersByConnectionId.remove(oldest.connectionId());
                evicted.add(oldest);
            }
            return list.isEmpty() ? null : list;
        });
        for (EmitterEntry old : evicted) {
            evictEmitter(userId, old.emitter(), "max_connections_exceeded");
        }
    }

    /**
     * Sends heartbeat comments to all local emitters, removes dead ones via {@code onDead},
     * and returns a snapshot of still-live connection IDs grouped by user.
     */
    public Map<UUID, List<String>> sendHeartbeatsAndSnapshot(BiConsumer<UUID, String> onDead) {
        Map<UUID, List<String>> liveSnapshot = new HashMap<>();
        for (Map.Entry<UUID, CopyOnWriteArrayList<EmitterEntry>> mapEntry : emittersByUser.entrySet()) {
            UUID userId = mapEntry.getKey();
            List<String> liveIds = new ArrayList<>();
            for (EmitterEntry entry : mapEntry.getValue()) {
                try {
                    entry.emitter().send(SseEmitter.event().comment("heartbeat"));
                    liveIds.add(entry.connectionId());
                } catch (IOException | IllegalStateException ex) {
                    metrics.recordSendError();
                    if (removeEntry(userId, entry)) {
                        onDead.accept(userId, entry.connectionId());
                    }
                }
            }
            if (!liveIds.isEmpty()) {
                liveSnapshot.put(userId, liveIds);
            }
        }
        return liveSnapshot;
    }

    /**
     * Broadcasts {@code event: resync} to all open local emitters so clients silently
     * reload missed inbox notifications without closing their SSE stream.
     */
    public void sendResyncAll(String reason, BiConsumer<UUID, String> onRemoved) {
        String safeReason = reason != null ? reason : "resync_required";
        for (Map.Entry<UUID, CopyOnWriteArrayList<EmitterEntry>> mapEntry : emittersByUser.entrySet()) {
            UUID userId = mapEntry.getKey();
            for (EmitterEntry entry : mapEntry.getValue()) {
                try {
                    entry.emitter().send(SseEmitter.event()
                            .name("resync")
                            .data(Map.of("reason", safeReason)));
                } catch (IOException | IllegalStateException ex) {
                    metrics.recordSendError();
                    if (removeEntry(userId, entry)) {
                        onRemoved.accept(userId, entry.connectionId());
                    }
                }
            }
        }
    }

    public String removeByEmitter(UUID userId, SseEmitter emitter) {
        CopyOnWriteArrayList<EmitterEntry> list = emittersByUser.get(userId);
        if (list == null) {
            return null;
        }
        for (EmitterEntry entry : list) {
            if (entry.emitter() == emitter) {
                if (removeEntry(userId, entry)) {
                    return entry.connectionId();
                }
                return null;
            }
        }
        return null;
    }

    public List<String> closeUser(UUID userId) {
        CopyOnWriteArrayList<EmitterEntry> list = emittersByUser.remove(userId);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<String> closedIds = new ArrayList<>(list.size());
        for (EmitterEntry entry : list) {
            emittersByConnectionId.remove(entry.connectionId());
            closedIds.add(entry.connectionId());
            try {
                entry.emitter().complete();
            } catch (IllegalStateException ignored) {
                // Already completed
            }
        }
        return closedIds;
    }

    public int activeConnectionCount(UUID userId) {
        CopyOnWriteArrayList<EmitterEntry> list = emittersByUser.get(userId);
        return list != null ? list.size() : 0;
    }

    public Map<UUID, List<String>> closeAllAndDrain() {
        Map<UUID, List<String>> drained = new HashMap<>();
        List<SseEmitter> toClose = new ArrayList<>();
        for (Map.Entry<UUID, CopyOnWriteArrayList<EmitterEntry>> mapEntry : emittersByUser.entrySet()) {
            List<String> ids = new ArrayList<>();
            for (EmitterEntry entry : mapEntry.getValue()) {
                ids.add(entry.connectionId());
                toClose.add(entry.emitter());
            }
            if (!ids.isEmpty()) {
                drained.put(mapEntry.getKey(), ids);
            }
        }
        emittersByUser.clear();
        emittersByConnectionId.clear();
        for (SseEmitter emitter : toClose) {
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Already completed
            }
        }
        return drained;
    }

    private EmitterHandle removeByConnectionId(String connectionId) {
        EmitterHandle handle = emittersByConnectionId.remove(connectionId);
        if (handle == null) {
            return null;
        }
        removeFromUserList(handle.userId(), handle.entry());
        return handle;
    }

    private boolean removeEntry(UUID userId, EmitterEntry entry) {
        EmitterHandle removed = emittersByConnectionId.remove(entry.connectionId());
        boolean removedFromList = removeFromUserList(userId, entry);
        return removed != null || removedFromList;
    }

    private boolean removeFromUserList(UUID userId, EmitterEntry entry) {
        CopyOnWriteArrayList<EmitterEntry> list = emittersByUser.get(userId);
        if (list == null) {
            return false;
        }
        boolean removed = list.remove(entry);
        if (list.isEmpty()) {
            emittersByUser.remove(userId, list);
        }
        return removed;
    }

    private void evictEmitter(UUID userId, SseEmitter old, String reason) {
        metrics.recordEvicted();
        String safeReason = reason != null ? reason : "max_connections_exceeded";
        try {
            old.send(SseEmitter.event()
                    .name("replaced")
                    .data(Map.of("reason", safeReason)));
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

    public record RegisteredEmitter(String connectionId, SseEmitter emitter) {
    }

    private record EmitterEntry(String connectionId, SseEmitter emitter) {
    }

    private record EmitterHandle(UUID userId, EmitterEntry entry) {
    }
}
