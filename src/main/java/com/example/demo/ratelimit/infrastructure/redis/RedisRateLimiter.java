package com.example.demo.ratelimit.infrastructure.redis;

import com.example.demo.ratelimit.RateLimitMetrics;
import com.example.demo.ratelimit.port.RateLimitDecision;
import com.example.demo.ratelimit.port.RateLimitPolicy;
import com.example.demo.ratelimit.port.RateLimiter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Locale;

/**
 * Redis adapter implementing {@link RateLimiter} with an atomic Lua token bucket
 * executed in a single round-trip.
 * <p>
 * Protected by the {@code rate-limiter} Resilience4j circuit breaker with a fail-open
 * policy so a Redis outage never blocks legitimate traffic.
 */
@Slf4j
@Component
public class RedisRateLimiter implements RateLimiter {

    private static final String TOKEN_BUCKET_LUA = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local rate = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local requested = tonumber(ARGV[4])
            local ttl_ms = tonumber(ARGV[5])

            local data = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(data[1])
            local last_ts = tonumber(data[2])

            if tokens == nil or last_ts == nil then
                tokens = capacity
                last_ts = now
            else
                local elapsed = math.max(0, now - last_ts)
                tokens = math.min(capacity, tokens + (elapsed * rate))
                last_ts = now
            end

            local allowed = 0
            local retry_after_ms = 0

            if tokens >= requested then
                allowed = 1
                tokens = tokens - requested
            else
                allowed = 0
                local deficit = requested - tokens
                retry_after_ms = math.ceil(deficit / rate)
            end

            local tokens_to_full = math.max(0, capacity - tokens)
            local reset_ms = math.ceil(tokens_to_full / rate)

            redis.call('HSET', key, 'tokens', string.format('%.6f', tokens), 'ts', tostring(last_ts))
            redis.call('PEXPIRE', key, ttl_ms)

            return { allowed, math.floor(tokens), retry_after_ms, reset_ms }
            """;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> TOKEN_BUCKET_SCRIPT = createScript();

    private final StringRedisTemplate redisTemplate;
    private final RateLimitRedisProperties properties;
    private final RateLimitMetrics metrics;
    private final CircuitBreaker circuitBreaker;
    private final Clock clock;

    public RedisRateLimiter(StringRedisTemplate redisTemplate,
                            RateLimitRedisProperties properties,
                            RateLimitMetrics metrics,
                            @Qualifier("rateLimiterCircuitBreaker") CircuitBreaker circuitBreaker,
                            Clock clock) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
        this.clock = clock;
    }

    @Override
    public RateLimitDecision consume(String key, RateLimitPolicy policy) {
        String bucketKey = bucketKey(policy.tier(), key);
        long nowMs = clock.instant().toEpochMilli();
        double ratePerMs = policy.refillTokensPerMillisecond();
        long ttlMs = Math.max(2_000L, (long) Math.ceil(policy.capacity() / ratePerMs) + 1_000L);

        try {
            @SuppressWarnings("unchecked")
            List<Object> result = circuitBreaker.executeSupplier(() ->
                    redisTemplate.execute(
                            TOKEN_BUCKET_SCRIPT,
                            List.of(bucketKey),
                            String.valueOf(policy.capacity()),
                            String.format(Locale.ROOT, "%.12f", ratePerMs),
                            String.valueOf(nowMs),
                            "1",
                            String.valueOf(ttlMs)
                    ));
            if (result == null || result.size() < 4) {
                metrics.recordError();
                metrics.recordDecision(policy.tier(), RateLimitMetrics.OUTCOME_FAIL_OPEN);
                return RateLimitDecision.failOpen(policy.capacity());
            }

            long allowedFlag = toLong(result.get(0));
            long remaining = toLong(result.get(1));
            long retryAfterMs = toLong(result.get(2));
            long resetMs = toLong(result.get(3));
            long resetEpochSeconds = (nowMs + resetMs + 999L) / 1_000L;

            if (allowedFlag == 1L) {
                metrics.recordDecision(policy.tier(), RateLimitMetrics.OUTCOME_ALLOWED);
                return RateLimitDecision.allowed(policy.capacity(), (int) remaining, resetEpochSeconds);
            }
            long retryAfterSeconds = Math.max(1L, (retryAfterMs + 999L) / 1_000L);
            metrics.recordDecision(policy.tier(), RateLimitMetrics.OUTCOME_REJECTED);
            return RateLimitDecision.rejected(policy.capacity(), resetEpochSeconds, retryAfterSeconds);
        } catch (CallNotPermittedException ex) {
            metrics.recordDecision(policy.tier(), RateLimitMetrics.OUTCOME_FAIL_OPEN);
            log.atDebug()
                    .setMessage("Rate-limit check failed open because circuit breaker is open")
                    .addKeyValue("tier", policy.tier())
                    .log();
            return RateLimitDecision.failOpen(policy.capacity());
        } catch (RuntimeException ex) {
            metrics.recordError();
            metrics.recordDecision(policy.tier(), RateLimitMetrics.OUTCOME_FAIL_OPEN);
            log.atWarn()
                    .setMessage("Rate-limit check failed open due to Redis error")
                    .addKeyValue("tier", policy.tier())
                    .setCause(ex)
                    .log();
            return RateLimitDecision.failOpen(policy.capacity());
        }
    }

    private String bucketKey(String tier, String clientKey) {
        return properties.keyPrefix() + ":" + tier + ":" + clientKey;
    }

    private static long toLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> createScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText(TOKEN_BUCKET_LUA);
        script.setResultType(List.class);
        return script;
    }
}
