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
     */
    void refreshLeases(Map<UUID, List<String>> activeConnectionsByUser);

    void unregister(UUID userId, String connectionId);

    void unregisterAll(Map<UUID, List<String>> connectionsByUser);
}
