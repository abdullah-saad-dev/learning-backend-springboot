package com.example.demo.auth.revocation;

import com.example.demo.auth.revocation.port.AccessTokenRevocationStore;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Spring Security {@link OAuth2TokenValidator} checking both per-token {@code jti}
 * denylist entries and per-user millisecond {@code revoked-before} timestamps via
 * the technology-agnostic {@link AccessTokenRevocationStore} port.
 */
@Component
public class JwtRevocationValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error REVOKED_ERROR =
            new OAuth2Error("invalid_token", "Access token has been revoked", null);

    private final AccessTokenRevocationStore revocationStore;

    public JwtRevocationValidator(AccessTokenRevocationStore revocationStore) {
        this.revocationStore = revocationStore;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        String jti = jwt.getId();
        UUID userId = parseUuid(jwt.getSubject());
        Long issuedAtMillis = extractIssuedAtMillis(jwt);

        if (jti == null && userId == null) {
            return OAuth2TokenValidatorResult.success();
        }
        if (revocationStore.isRevoked(jti, userId, issuedAtMillis)) {
            return OAuth2TokenValidatorResult.failure(REVOKED_ERROR);
        }
        return OAuth2TokenValidatorResult.success();
    }

    private static Long extractIssuedAtMillis(Jwt jwt) {
        Object claim = jwt.getClaim("iat_ms");
        if (claim instanceof Number number) {
            return number.longValue();
        }
        if (jwt.getIssuedAt() != null) {
            return jwt.getIssuedAt().toEpochMilli();
        }
        return null;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
