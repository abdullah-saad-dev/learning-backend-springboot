package com.example.demo.notifications.sse;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Centralizes registration and recording of all SSE and cross-replica transport
 * Micrometer metrics so neither the broker nor infrastructure adapters duplicate
 * meter definitions.
 */
@Component
public class SseMetrics {

    public static final String CHANNEL_NOTIFICATIONS = "notifications";
    public static final String CHANNEL_COMMENTS = "comments";
    public static final String CHANNEL_EVICTIONS = "evictions";

    private static final String[] CHANNELS = {
            CHANNEL_NOTIFICATIONS, CHANNEL_COMMENTS, CHANNEL_EVICTIONS
    };

    private final MeterRegistry meterRegistry;
    private final Counter evictedCounter;
    private final Counter sendErrorCounter;
    private final Counter replayDeliveredCounter;
    private final Counter replayResyncCounter;
    private final Map<String, Counter> redisPublishedCounters;
    private final Map<String, Counter> redisReceivedCounters;
    private final Map<String, Counter> redisPublishErrorCounters;
    private final Counter redisReceiveErrorCounter;
    private final Counter redisRegistryErrorCounter;
    private final Counter redisReconciliationCounter;

    public SseMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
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

        this.redisPublishedCounters = buildChannelCounters(
                "sse.redis.published",
                "SSE messages published to Redis Pub/Sub"
        );
        this.redisReceivedCounters = buildChannelCounters(
                "sse.redis.received",
                "SSE messages received from Redis Pub/Sub"
        );
        this.redisPublishErrorCounters = buildChannelCounters(
                "sse.redis.publish.errors",
                "Failed attempts to publish SSE messages to Redis Pub/Sub"
        );
        this.redisReceiveErrorCounter = Counter.builder("sse.redis.receive.errors")
                .description("Failed attempts to deserialize or dispatch Redis SSE messages")
                .register(meterRegistry);
        this.redisRegistryErrorCounter = Counter.builder("sse.redis.registry.errors")
                .description("Failed SSE global connection registry operations in Redis")
                .register(meterRegistry);
        this.redisReconciliationCounter = Counter.builder("sse.redis.reconciliations")
                .description("Completed SSE global connection reconciliations after Redis recovery or restart")
                .register(meterRegistry);
    }

    public void registerEmitterGauges(Supplier<Number> activeEmitters, Supplier<Number> activeUsers) {
        Gauge.builder("sse.emitters.active", activeEmitters)
                .description("Current number of open SSE notification streams")
                .register(meterRegistry);
        Gauge.builder("sse.emitters.users.active", activeUsers)
                .description("Current number of distinct users with active SSE streams")
                .register(meterRegistry);
    }

    public void registerRedisHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("sse.redis.health", healthSupplier)
                .description("Current SSE Redis health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordEvicted() {
        evictedCounter.increment();
    }

    public void recordSendError() {
        sendErrorCounter.increment();
    }

    public void recordReplayDelivered() {
        replayDeliveredCounter.increment();
    }

    public void recordReplayResync() {
        replayResyncCounter.increment();
    }

    public void recordRedisPublished(String channelTag) {
        counterFor(redisPublishedCounters, channelTag).increment();
    }

    public void recordRedisReceived(String channelTag) {
        counterFor(redisReceivedCounters, channelTag).increment();
    }

    public void recordRedisPublishError(String channelTag) {
        counterFor(redisPublishErrorCounters, channelTag).increment();
    }

    public void recordRedisReceiveError() {
        redisReceiveErrorCounter.increment();
    }

    public void recordRedisRegistryError() {
        redisRegistryErrorCounter.increment();
    }

    public void recordRedisReconciliation() {
        redisReconciliationCounter.increment();
    }

    private Map<String, Counter> buildChannelCounters(String name, String description) {
        Map<String, Counter> map = new java.util.HashMap<>();
        for (String channel : CHANNELS) {
            map.put(channel, Counter.builder(name)
                    .tag("channel", channel)
                    .description(description)
                    .register(meterRegistry));
        }
        return Map.copyOf(map);
    }

    private static Counter counterFor(Map<String, Counter> counters, String channelTag) {
        Counter counter = counters.get(channelTag);
        return counter != null ? counter : counters.get(CHANNEL_NOTIFICATIONS);
    }
}
