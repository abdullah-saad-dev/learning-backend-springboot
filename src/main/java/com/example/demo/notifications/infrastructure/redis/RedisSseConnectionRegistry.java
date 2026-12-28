package com.example.demo.notifications.infrastructure.redis;

import com.example.demo.notifications.sse.port.SseConnectionRegistry;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Redis-backed global SSE connection registry using an atomic Lua script for
 * FIFO registration and eviction across replicas, plus TTL leases refreshed by
 * each replica's heartbeat loop.
 */
@Component
public class RedisSseConnectionRegistry implements SseConnectionRegistry {

    private static final String REGISTER_LUA = """
            local zsetKey = KEYS[1]
            local seqKey = KEYS[2]
            local connKey = KEYS[3]

            local connId = ARGV[1]
            local maxConn = tonumber(ARGV[2])
            local leaseSec = tonumber(ARGV[3])
            local connKeyPrefix = ARGV[4]
            local userId = ARGV[5]

            local existing = redis.call('ZRANGE', zsetKey, 0, -1)
            for _, member in ipairs(existing) do
                if redis.call('EXISTS', connKeyPrefix .. member) == 0 then
                    redis.call('ZREM', zsetKey, member)
                end
            end

            redis.call('SET', connKey, userId, 'EX', leaseSec)
            local seq = redis.call('INCR', seqKey)
            redis.call('EXPIRE', seqKey, 86400)
            redis.call('ZADD', zsetKey, seq, connId)
            redis.call('EXPIRE', zsetKey, leaseSec * 2)

            local count = redis.call('ZCARD', zsetKey)
            local evicted = {}
            if count > maxConn then
                local excess = count - maxConn
                evicted = redis.call('ZRANGE', zsetKey, 0, excess - 1)
                for _, oldId in ipairs(evicted) do
                    redis.call('ZREM', zsetKey, oldId)
                    redis.call('DEL', connKeyPrefix .. oldId)
                end
            end
            return evicted
            """;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> REGISTER_SCRIPT = new DefaultRedisScript<>(REGISTER_LUA, List.class);

    private final StringRedisTemplate redisTemplate;
    private final SseRedisProperties properties;

    public RedisSseConnectionRegistry(StringRedisTemplate redisTemplate, SseRedisProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    @Override
    public List<String> register(UUID userId, String connectionId, int maxConnections) {
        long leaseSeconds = properties.connectionLeaseSeconds();
        List<String> keys = List.of(
                userConnectionsKey(userId),
                userSequenceKey(userId),
                connectionKey(connectionId)
        );
        @SuppressWarnings("unchecked")
        List<Object> raw = redisTemplate.execute(
                REGISTER_SCRIPT,
                keys,
                connectionId,
                String.valueOf(maxConnections),
                String.valueOf(leaseSeconds),
                connectionKeyPrefix(),
                userId.toString()
        );
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(Object::toString).toList();
    }

    @Override
    public void refreshLeases(Map<UUID, List<String>> activeConnectionsByUser) {
        if (activeConnectionsByUser == null || activeConnectionsByUser.isEmpty()) {
            return;
        }
        long leaseSeconds = properties.connectionLeaseSeconds();
        long zsetTtlSeconds = leaseSeconds * 2L;
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (Map.Entry<UUID, List<String>> entry : activeConnectionsByUser.entrySet()) {
                byte[] zsetKey = bytes(userConnectionsKey(entry.getKey()));
                connection.keyCommands().expire(zsetKey, zsetTtlSeconds);
                for (String connId : entry.getValue()) {
                    // EXPIRE never resurrects an already-deleted/evicted connection key.
                    connection.keyCommands().expire(bytes(connectionKey(connId)), leaseSeconds);
                }
            }
            return null;
        });
    }

    @Override
    public void unregister(UUID userId, String connectionId) {
        redisTemplate.opsForZSet().remove(userConnectionsKey(userId), connectionId);
        redisTemplate.delete(connectionKey(connectionId));
    }

    @Override
    public void unregisterAll(Map<UUID, List<String>> connectionsByUser) {
        if (connectionsByUser == null || connectionsByUser.isEmpty()) {
            return;
        }
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (Map.Entry<UUID, List<String>> entry : connectionsByUser.entrySet()) {
                byte[] zsetKey = bytes(userConnectionsKey(entry.getKey()));
                for (String connId : entry.getValue()) {
                    connection.zSetCommands().zRem(zsetKey, bytes(connId));
                    connection.keyCommands().del(bytes(connectionKey(connId)));
                }
            }
            return null;
        });
    }

    private String userConnectionsKey(UUID userId) {
        return properties.keyPrefix() + ":connections:" + userId;
    }

    private String userSequenceKey(UUID userId) {
        return properties.keyPrefix() + ":seq:" + userId;
    }

    private String connectionKeyPrefix() {
        return properties.keyPrefix() + ":conn:";
    }

    private String connectionKey(String connectionId) {
        return connectionKeyPrefix() + connectionId;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
