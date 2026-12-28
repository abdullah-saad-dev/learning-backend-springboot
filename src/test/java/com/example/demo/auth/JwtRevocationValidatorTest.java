package com.example.demo.auth;

import com.example.demo.auth.revocation.JwtRevocationValidator;
import com.example.demo.auth.revocation.port.AccessTokenRevocationStore;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class JwtRevocationValidatorTest {

    private static final UUID USER_ID = UUID.fromString("01f12000-0000-7000-8000-000000000001");

    @Test
    void rejectsRevokedTokenWithInvalidTokenError() {
        CapturingStore store = new CapturingStore(true);
        JwtRevocationValidator validator = new JwtRevocationValidator(store);

        Jwt jwt = Jwt.withTokenValue("tok")
                .header("alg", "HS256")
                .jti("jti-123")
                .subject(USER_ID.toString())
                .issuedAt(Instant.parse("2026-12-28T12:00:00Z"))
                .claim("iat_ms", 1798459200456L)
                .build();

        OAuth2TokenValidatorResult result = validator.validate(jwt);

        assertThat(result.hasErrors()).isTrue();
        assertThat(result.getErrors().iterator().next().getErrorCode()).isEqualTo("invalid_token");
        assertThat(store.lastJti).isEqualTo("jti-123");
        assertThat(store.lastUserId).isEqualTo(USER_ID);
        assertThat(store.lastIssuedAtMs).isEqualTo(1798459200456L);
    }

    @Test
    void allowsNonRevokedTokenAndFallsBackToIatSecondsWhenIatMsIsAbsent() {
        CapturingStore store = new CapturingStore(false);
        JwtRevocationValidator validator = new JwtRevocationValidator(store);
        Instant issuedAt = Instant.parse("2026-12-28T12:00:00Z");

        Jwt jwt = Jwt.withTokenValue("tok")
                .header("alg", "HS256")
                .jti("jti-456")
                .subject(USER_ID.toString())
                .issuedAt(issuedAt)
                .build();

        OAuth2TokenValidatorResult result = validator.validate(jwt);

        assertThat(result.hasErrors()).isFalse();
        assertThat(store.lastIssuedAtMs).isEqualTo(issuedAt.toEpochMilli());
    }

    @Test
    void skipsStoreLookupWhenBothJtiAndUserIdAreAbsent() {
        CapturingStore store = new CapturingStore(true);
        JwtRevocationValidator validator = new JwtRevocationValidator(store);

        Jwt jwt = Jwt.withTokenValue("tok")
                .header("alg", "HS256")
                .claim("scope", "read")
                .build();

        OAuth2TokenValidatorResult result = validator.validate(jwt);

        assertThat(result.hasErrors()).isFalse();
        assertThat(store.calls).isZero();
    }

    private static final class CapturingStore implements AccessTokenRevocationStore {
        private final boolean revoked;
        int calls;
        String lastJti;
        UUID lastUserId;
        Long lastIssuedAtMs;

        CapturingStore(boolean revoked) {
            this.revoked = revoked;
        }

        @Override
        public void revokeToken(String jti, Instant expiresAt) {
        }

        @Override
        public void revokeAllForUser(UUID userId) {
        }

        @Override
        public boolean isRevoked(String jti, UUID userId, Long issuedAtMillis) {
            calls++;
            lastJti = jti;
            lastUserId = userId;
            lastIssuedAtMs = issuedAtMillis;
            return revoked;
        }
    }
}
