package com.example.demo.auth.otp.port;

import com.example.demo.auth.exceptions.OtpStorageUnavailableException;

import java.time.Duration;
import java.util.Optional;

/**
 * Narrow, provider-agnostic port for storing ephemeral signup OTP records.
 * <p>
 * Implementations (e.g., Redis, DynamoDB, Memcached) must honor the same contract:
 * <ul>
 *   <li>{@code save} persists or overwrites the record with an auto-expiring {@code ttl};
 *       if {@code ttl} is null or non-positive, the record must be deleted instead.</li>
 *   <li>{@code findByEmail} returns {@link Optional#empty()} when absent or expired.</li>
 *   <li>{@code deleteByEmail} is idempotent.</li>
 *   <li>Any storage outage or open circuit breaker throws {@link OtpStorageUnavailableException}.</li>
 * </ul>
 * Callers are expected to pass a normalized (trimmed, lowercase) email address.
 */
public interface OtpStore {

    void save(String normalizedEmail, OtpRecord record, Duration ttl);

    Optional<OtpRecord> findByEmail(String normalizedEmail);

    void deleteByEmail(String normalizedEmail);
}
