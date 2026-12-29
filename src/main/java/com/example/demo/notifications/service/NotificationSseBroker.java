package com.example.demo.notifications.service;

import com.example.demo.auth.events.UserAccountDeletedEvent;
import com.example.demo.notifications.dto.NotificationReplayResult;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.events.SseEvictionMessage;
import com.example.demo.notifications.events.TaskCommentPushEvent;
import com.example.demo.notifications.sse.LocalSseEmitterStore;
import com.example.demo.notifications.sse.LocalSseEmitterStore.RegisteredEmitter;
import com.example.demo.notifications.sse.SseMetrics;
import com.example.demo.notifications.sse.port.SseConnectionRegistry;
import com.example.demo.notifications.sse.port.SseEventPublisher;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thin application coordinator for Server-Sent Events.
 * <p>
 * Depends strictly on SSE ports ({@link SseEventPublisher}, {@link SseConnectionRegistry})
 * rather than any specific broker technology so infrastructure adapters (Redis today,
 * AWS later) can be swapped without modifying domain or application logic.
 * <p>
 * Delivers {@link NotificationPushEvent} and {@link TaskCommentPushEvent} strictly
 * {@code AFTER_COMMIT}. If the external pub/sub or registry is temporarily unreachable,
 * delivery and connection-cap enforcement degrade gracefully to this replica.
 */
@Slf4j
@Component
public class NotificationSseBroker {

    private static final String EVICTION_REASON_MAX_CONNECTIONS = "max_connections_exceeded";

    private final LocalSseEmitterStore localStore;
    private final SseEventPublisher eventPublisher;
    private final SseConnectionRegistry connectionRegistry;
    private final SseMetrics metrics;
    private final AtomicBoolean needsReconcile = new AtomicBoolean(false);

    @Value("${app.sse.emitter-timeout-ms:1800000}")
    private long emitterTimeoutMs = 1_800_000L;

    @Value("${app.sse.max-connections-per-user:3}")
    private int maxConnectionsPerUser = 3;

    public NotificationSseBroker(LocalSseEmitterStore localStore,
                                 SseEventPublisher eventPublisher,
                                 SseConnectionRegistry connectionRegistry,
                                 SseMetrics metrics) {
        this.localStore = localStore;
        this.eventPublisher = eventPublisher;
        this.connectionRegistry = connectionRegistry;
        this.metrics = metrics;
    }

    public SseEmitter subscribe(UUID userId) {
        int cap = Math.max(maxConnectionsPerUser, 1);
        RegisteredEmitter registered = localStore.open(userId, emitterTimeoutMs, this::unregisterSafely);
        String connectionId = registered.connectionId();

        try {
            List<String> evictedIds = connectionRegistry.register(userId, connectionId, cap);
            for (String evictedId : evictedIds) {
                evictLocallyOrBroadcast(userId, evictedId);
            }
        } catch (RuntimeException ex) {
            needsReconcile.set(true);
            metrics.recordRedisRegistryError();
            log.atWarn()
                    .setMessage("SSE global connection registry unavailable; falling back to local cap enforcement")
                    .addKeyValue("userId", userId)
                    .setCause(ex)
                    .log();
            localStore.enforceLocalCap(userId, cap);
        }

        if (!localStore.sendConnected(userId, connectionId, registered.emitter())) {
            unregisterSafely(userId, connectionId);
        }
        return registered.emitter();
    }

    /**
     * Replays missed notifications after a reconnect, or signals {@code resync} when the
     * anchor ID is invalid/unknown/archived or more than {@code app.sse.replay-max-events}
     * notifications were missed.
     */
    public void deliverReplay(UUID userId, SseEmitter emitter, NotificationReplayResult replay) {
        localStore.deliverReplay(userId, emitter, replay, this::unregisterSafely);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationPush(NotificationPushEvent event) {
        if (event == null || event.recipientId() == null || event.payload() == null) {
            return;
        }
        try {
            eventPublisher.publishNotification(event);
        } catch (RuntimeException ex) {
            needsReconcile.set(true);
            log.atWarn()
                    .setMessage("SSE event publish failed; falling back to local replica delivery")
                    .addKeyValue("recipientId", event.recipientId())
                    .setCause(ex)
                    .log();
            localStore.deliverNotification(event);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskCommentPush(TaskCommentPushEvent event) {
        if (event == null || event.recipientIds() == null || event.payload() == null) {
            return;
        }
        try {
            eventPublisher.publishTaskComment(event);
        } catch (RuntimeException ex) {
            needsReconcile.set(true);
            log.atWarn()
                    .setMessage("SSE task comment publish failed; falling back to local replica delivery")
                    .addKeyValue("taskId", event.payload().taskId())
                    .setCause(ex)
                    .log();
            localStore.deliverTaskComment(event);
        }
    }

    @Scheduled(fixedRateString = "${app.sse.heartbeat-interval-ms:25000}")
    public void sendHeartbeats() {
        Map<UUID, List<String>> liveSnapshot = localStore.sendHeartbeatsAndSnapshot(this::unregisterSafely);
        if (liveSnapshot.isEmpty()) {
            if (needsReconcile.get()) {
                try {
                    connectionRegistry.markSynchronized();
                    needsReconcile.set(false);
                } catch (RuntimeException ex) {
                    metrics.recordRedisRegistryError();
                }
            }
            return;
        }
        try {
            if (needsReconcile.get() || !connectionRegistry.refreshLeases(liveSnapshot)) {
                reconcileWithRegistry(liveSnapshot);
            }
        } catch (RuntimeException ex) {
            needsReconcile.set(true);
            metrics.recordRedisRegistryError();
            log.atWarn()
                    .setMessage("SSE lease refresh/reconciliation failed; will retry on next heartbeat")
                    .setCause(ex)
                    .log();
        }
    }

    private void reconcileWithRegistry(Map<UUID, List<String>> liveSnapshot) {
        connectionRegistry.markSynchronized();
        int cap = Math.max(maxConnectionsPerUser, 1);
        for (Map.Entry<UUID, List<String>> entry : liveSnapshot.entrySet()) {
            UUID userId = entry.getKey();
            for (String connId : entry.getValue()) {
                List<String> evictedIds = connectionRegistry.register(userId, connId, cap);
                for (String evictedId : evictedIds) {
                    evictLocallyOrBroadcast(userId, evictedId);
                }
            }
        }
        needsReconcile.set(false);
        metrics.recordRedisReconciliation();
        localStore.sendResyncAll("redis_recovered", this::unregisterSafely);
        log.atInfo()
                .setMessage("reconciled local SSE connections with global registry after recovery")
                .addKeyValue("users", liveSnapshot.size())
                .log();
    }

    public void remove(UUID userId, SseEmitter emitter) {
        String connectionId = localStore.removeByEmitter(userId, emitter);
        if (connectionId != null) {
            unregisterSafely(userId, connectionId);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        UUID userId = event.userId();
        List<String> closedIds = localStore.closeUser(userId);
        if (closedIds.isEmpty()) {
            return;
        }
        try {
            connectionRegistry.unregisterAll(Map.of(userId, closedIds));
        } catch (RuntimeException ex) {
            metrics.recordRedisRegistryError();
            log.atWarn()
                    .setMessage("Failed to unregister SSE connections for deleted user")
                    .addKeyValue("userId", userId)
                    .setCause(ex)
                    .log();
        }
    }

    public int activeConnectionCount(UUID userId) {
        return localStore.activeConnectionCount(userId);
    }

    @PreDestroy
    public void closeAll() {
        Map<UUID, List<String>> drained = localStore.closeAllAndDrain();
        if (drained.isEmpty()) {
            return;
        }
        try {
            connectionRegistry.unregisterAll(drained);
        } catch (RuntimeException ex) {
            metrics.recordRedisRegistryError();
            log.atWarn()
                    .setMessage("Failed to unregister local SSE connections during shutdown")
                    .setCause(ex)
                    .log();
        }
    }

    private void evictLocallyOrBroadcast(UUID userId, String evictedConnectionId) {
        if (localStore.evictConnection(userId, evictedConnectionId, EVICTION_REASON_MAX_CONNECTIONS)) {
            return;
        }
        try {
            eventPublisher.publishEviction(
                    new SseEvictionMessage(userId, evictedConnectionId, EVICTION_REASON_MAX_CONNECTIONS)
            );
        } catch (RuntimeException ex) {
            log.atWarn()
                    .setMessage("Failed to publish cross-replica SSE eviction command")
                    .addKeyValue("userId", userId)
                    .addKeyValue("evictedConnectionId", evictedConnectionId)
                    .setCause(ex)
                    .log();
        }
    }

    private void unregisterSafely(UUID userId, String connectionId) {
        try {
            connectionRegistry.unregister(userId, connectionId);
        } catch (RuntimeException ex) {
            metrics.recordRedisRegistryError();
            log.atDebug()
                    .setMessage("Failed to unregister SSE connection from global registry")
                    .addKeyValue("userId", userId)
                    .addKeyValue("connectionId", connectionId)
                    .setCause(ex)
                    .log();
        }
    }
}
