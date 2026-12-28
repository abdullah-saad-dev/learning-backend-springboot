package com.example.demo.auth.revocation.port;

import java.time.Instant;
import java.util.UUID;

/**
 * Technology-agnostic outbound port for immediate access-token (JWT) revocation.
 * <p>
 * Contract:
 * <ul>
 *   <li>{@link #revokeToken} denylists a single token ID ({@code jti}) until {@code expiresAt}.</li>
 *   <li>{@link #revokeAllForUser} records a per-user millisecond cutoff invalidating all tokens
 *       issued at or before that instant while letting subsequent logins succeed immediately.</li>
 *   <li>{@link #isRevoked} checks both keys and fails open (returns {@code false}) if the
 *       backing store is temporarily unreachable.</li>
 * </ul>
 */
public interface AccessTokenRevocationStore {

    void revokeToken(String jti, Instant expiresAt);

    void revokeAllForUser(UUID userId);

    boolean isRevoked(String jti, UUID userId, Long issuedAtMillis);
}
