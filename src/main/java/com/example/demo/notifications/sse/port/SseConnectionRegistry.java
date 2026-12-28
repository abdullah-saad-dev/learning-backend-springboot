package com.example.demo.notifications.sse.port;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Outbound port for tracking active SSE connections globally across replicas
 * and enforcing the per-user connection cap in FIFO order.
 * <p>
 * Contract: implementations throw a runtime exception on transport failure so
 * callers can fall back to local enforcement and record metrics.
 */
public interface SseConnectionRegistry {

    /**
     * Registers a new connection and atomically returns any older connection IDs
     * evicted because the user exceeded {@code maxConnections}.
     */
    List<String> register(UUID userId, String connectionId, int maxConnections);

    /**
     * Extends leases for all live connections owned by this replica without
     * resurrecting connections that were already evicted or removed.
     *
     * @return {@code true} if the registry epoch matches and leases were refreshed,
     * or {@code false} if the registry was reset/restarted and callers must reconcile
     */
    boolean refreshLeases(Map<UUID, List<String>> activeConnectionsByUser);

    /**
     * Ensures the registry epoch exists and caches it locally so subsequent
     * heartbeats can detect silent restarts or flushes.
     */
    void markSynchronized();

    void unregister(UUID userId, String connectionId);

    void unregisterAll(Map<UUID, List<String>> connectionsByUser);
}
