package com.example.demo.ratelimit.port;

import java.time.Duration;

/**
 * Token-bucket policy for a named rate-limit tier (for example {@code auth} or {@code api}).
 */
public record RateLimitPolicy(
        String tier,
        int capacity,
        int refillTokens,
        Duration refillPeriod
) {
    public RateLimitPolicy {
        if (tier == null || tier.isBlank()) {
            throw new IllegalArgumentException("tier must not be blank");
        }
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        if (refillTokens < 1) {
            throw new IllegalArgumentException("refillTokens must be >= 1");
        }
        if (refillPeriod == null || refillPeriod.toMillis() <= 0) {
            throw new IllegalArgumentException("refillPeriod must be positive");
        }
    }

    public double refillTokensPerMillisecond() {
        return (double) refillTokens / (double) refillPeriod.toMillis();
    }
}
