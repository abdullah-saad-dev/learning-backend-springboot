package com.example.demo.auth.infrastructure.redis;

import com.example.demo.auth.revocation.AuthRevocationMetrics;
import com.example.demo.auth.revocation.port.AccessTokenRevocationStore;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Redis adapter implementing {@link AccessTokenRevocationStore} using short-TTL
 * per-token {@code jti} denylist entries and per-user millisecond {@code revoked-before}
 * timestamps, checked in a single {@code MGET} round-trip per request.
 * <p>
 * Protected by the {@code auth-revocation} Resilience4j circuit breaker with a
 * fail-open policy so a Redis outage never locks out all authenticated users.
 */
@Slf4j
@Component
public class RedisAccessTokenRevocationStore implements AccessTokenRevocationStore {

    private final StringRedisTemplate redisTemplate;
    private final AuthRevocationProperties properties;
    private final AuthRevocationMetrics metrics;
    private final CircuitBreaker circuitBreaker;
    private final Clock clock;
    private final int jwtTtlMinutes;

    public RedisAccessTokenRevocationStore(
            StringRedisTemplate redisTemplate,
            AuthRevocationProperties properties,
            AuthRevocationMetrics metrics,
            @Qualifier("authRevocationCircuitBreaker") CircuitBreaker circuitBreaker,
            Clock clock,
            @Value("${app.jwt.ttl-minutes:15}") int jwtTtlMinutes) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
        this.clock = clock;
        this.jwtTtlMinutes = Math.max(jwtTtlMinutes, 1);
    }

    @Override
    public void revokeToken(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        Duration remaining = Duration.between(clock.instant(), expiresAt);
        if (!remaining.isPositive()) {
            return;
        }
        Duration ttl = remaining.plus(properties.clockSkewBuffer());
        try {
            circuitBreaker.executeRunnable(() ->
                    redisTemplate.opsForValue().set(tokenKey(jti), "1", ttl));
            metrics.recordRevocation(AuthRevocationMetrics.SCOPE_TOKEN);
        } catch (CallNotPermittedException ex) {
            log.atWarn()
                    .setMessage("Skipping JWT jti revocation because auth-revocation circuit breaker is open")
                    .addKeyValue("jti", jti)
                    .log();
        } catch (RuntimeException ex) {
            metrics.recordError();
            log.atWarn()
                    .setMessage("Failed to store revoked JWT jti in Redis; relying on short token TTL")
                    .addKeyValue("jti", jti)
                    .setCause(ex)
                    .log();
        }
    }

    @Override
    public void revokeAllForUser(UUID userId) {
        if (userId == null) {
            return;
        }
        long revokedBeforeMs = clock.instant().toEpochMilli();
        Duration ttl = Duration.ofMinutes(jwtTtlMinutes).plus(properties.clockSkewBuffer());
        try {
            circuitBreaker.executeRunnable(() ->
                    redisTemplate.opsForValue().set(userKey(userId), String.valueOf(revokedBeforeMs), ttl));
            metrics.recordRevocation(AuthRevocationMetrics.SCOPE_USER);
        } catch (CallNotPermittedException ex) {
            log.atWarn()
                    .setMessage("Skipping user-wide JWT revocation because auth-revocation circuit breaker is open")
                    .addKeyValue("userId", userId)
                    .log();
        } catch (RuntimeException ex) {
            metrics.recordError();
            log.atWarn()
                    .setMessage("Failed to store user-wide JWT revocation timestamp in Redis")
                    .addKeyValue("userId", userId)
                    .setCause(ex)
                    .log();
        }
    }

    @Override
    public boolean isRevoked(String jti, UUID userId, Long issuedAtMillis) {
        List<String> keys = new ArrayList<>(2);
        int tokenIdx = -1;
        int userIdx = -1;
        if (jti != null && !jti.isBlank()) {
            tokenIdx = keys.size();
            keys.add(tokenKey(jti));
        }
        if (userId != null && issuedAtMillis != null) {
            userIdx = keys.size();
            keys.add(userKey(userId));
        }
        if (keys.isEmpty()) {
            return false;
        }

        try {
            List<String> values = circuitBreaker.executeSupplier(() ->
                    redisTemplate.opsForValue().multiGet(keys));
            if (values == null || values.isEmpty()) {
                return false;
            }
            if (tokenIdx >= 0 && tokenIdx < values.size() && values.get(tokenIdx) != null) {
                metrics.recordRejected(AuthRevocationMetrics.SCOPE_TOKEN);
                return true;
            }
            if (userIdx >= 0 && userIdx < values.size()) {
                String rawCutoff = values.get(userIdx);
                if (rawCutoff != null && isIssuedAtOrBefore(issuedAtMillis, rawCutoff)) {
                    metrics.recordRejected(AuthRevocationMetrics.SCOPE_USER);
                    return true;
                }
            }
            return false;
        } catch (CallNotPermittedException ex) {
            metrics.recordFailOpen();
            log.atDebug()
                    .setMessage("JWT revocation check failed open because circuit breaker is open")
                    .log();
            return false;
        } catch (RuntimeException ex) {
            metrics.recordError();
            metrics.recordFailOpen();
            log.atWarn()
                    .setMessage("JWT revocation check failed open due to Redis error")
                    .setCause(ex)
                    .log();
            return false;
        }
    }

    private static boolean isIssuedAtOrBefore(long issuedAtMillis, String rawCutoff) {
        try {
            long revokedBeforeMs = Long.parseLong(rawCutoff);
            return issuedAtMillis <= revokedBeforeMs;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private String tokenKey(String jti) {
        return properties.keyPrefix() + ":token:" + jti;
    }

    private String userKey(UUID userId) {
        return properties.keyPrefix() + ":user:" + userId;
    }
}
