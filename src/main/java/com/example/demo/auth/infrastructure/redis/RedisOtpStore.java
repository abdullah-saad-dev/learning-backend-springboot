package com.example.demo.auth.infrastructure.redis;

import com.example.demo.auth.exceptions.OtpStorageUnavailableException;
import com.example.demo.auth.otp.OtpMetrics;
import com.example.demo.auth.otp.port.OtpRecord;
import com.example.demo.auth.otp.port.OtpStore;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;

/**
 * Pluggable Redis adapter implementing {@link OtpStore} with native Redis TTL auto-expiry,
 * Jackson 3 JSON serialization, and protection from the {@code otp-redis} Resilience4j
 * circuit breaker.
 * <p>
 * Enabled when {@code app.otp.store=redis} (default). Swapping to another provider requires
 * only adding a new {@link OtpStore} implementation gated by its own property value.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.otp.store", havingValue = "redis", matchIfMissing = true)
public class RedisOtpStore implements OtpStore {

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final OtpRedisProperties properties;
    private final OtpMetrics metrics;
    private final CircuitBreaker circuitBreaker;

    public RedisOtpStore(StringRedisTemplate redisTemplate,
                         ObjectMapper objectMapper,
                         OtpRedisProperties properties,
                         OtpMetrics metrics,
                         @Qualifier("otpRedisCircuitBreaker") CircuitBreaker circuitBreaker) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public void save(String normalizedEmail, OtpRecord record, Duration ttl) {
        if (ttl == null || !ttl.isPositive()) {
            deleteByEmail(normalizedEmail);
            return;
        }
        String key = keyFor(normalizedEmail);
        String json = objectMapper.writeValueAsString(record);
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.opsForValue().set(key, json, ttl));
        } catch (CallNotPermittedException ex) {
            log.atWarn()
                    .setMessage("OTP store save rejected because otp-redis circuit breaker is open")
                    .log();
            throw new OtpStorageUnavailableException("OTP store circuit breaker is open", ex);
        } catch (RuntimeException ex) {
            metrics.recordStoreError();
            log.atWarn()
                    .setMessage("Failed to persist signup OTP in Redis")
                    .setCause(ex)
                    .log();
            throw new OtpStorageUnavailableException("OTP store is temporarily unavailable", ex);
        }
    }

    @Override
    public Optional<OtpRecord> findByEmail(String normalizedEmail) {
        String key = keyFor(normalizedEmail);
        String json;
        try {
            json = circuitBreaker.executeSupplier(() -> redisTemplate.opsForValue().get(key));
        } catch (CallNotPermittedException ex) {
            log.atWarn()
                    .setMessage("OTP store lookup rejected because otp-redis circuit breaker is open")
                    .log();
            throw new OtpStorageUnavailableException("OTP store circuit breaker is open", ex);
        } catch (RuntimeException ex) {
            metrics.recordStoreError();
            log.atWarn()
                    .setMessage("Failed to read signup OTP from Redis")
                    .setCause(ex)
                    .log();
            throw new OtpStorageUnavailableException("OTP store is temporarily unavailable", ex);
        }

        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(json, OtpRecord.class));
        } catch (JacksonException ex) {
            log.atWarn()
                    .setMessage("Removing unreadable signup OTP payload from Redis")
                    .setCause(ex)
                    .log();
            deleteByEmail(normalizedEmail);
            return Optional.empty();
        }
    }

    @Override
    public void deleteByEmail(String normalizedEmail) {
        String key = keyFor(normalizedEmail);
        try {
            circuitBreaker.executeRunnable(() -> redisTemplate.delete(key));
        } catch (CallNotPermittedException ex) {
            log.atWarn()
                    .setMessage("OTP store delete rejected because otp-redis circuit breaker is open")
                    .log();
            throw new OtpStorageUnavailableException("OTP store circuit breaker is open", ex);
        } catch (RuntimeException ex) {
            metrics.recordStoreError();
            log.atWarn()
                    .setMessage("Failed to delete signup OTP from Redis")
                    .setCause(ex)
                    .log();
            throw new OtpStorageUnavailableException("OTP store is temporarily unavailable", ex);
        }
    }

    private String keyFor(String normalizedEmail) {
        return properties.keyPrefix() + ":" + normalizedEmail;
    }
}
