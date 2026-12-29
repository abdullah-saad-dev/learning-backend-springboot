package com.example.demo.auth.otp.port;

import java.time.Instant;

/**
 * Immutable provider-agnostic representation of a pending signup OTP record.
 * Raw OTP codes are never stored; only their SHA-256 hex digest is persisted.
 */
public record OtpRecord(
        String otpHash,
        Instant expiresAt,
        boolean verified,
        int failedAttempts,
        Instant createdAt
) {
    public OtpRecord withFailedAttempts(int nextFailedAttempts) {
        return new OtpRecord(otpHash, expiresAt, verified, nextFailedAttempts, createdAt);
    }

    public OtpRecord asVerified() {
        return new OtpRecord(otpHash, expiresAt, true, failedAttempts, createdAt);
    }
}
