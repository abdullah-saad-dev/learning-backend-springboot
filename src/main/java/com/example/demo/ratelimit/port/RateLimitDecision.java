package com.example.demo.ratelimit.port;

/**
 * Result of evaluating a rate-limit request against a configured {@link RateLimitPolicy}.
 */
public record RateLimitDecision(
        boolean allowed,
        int limit,
        int remaining,
        long resetEpochSeconds,
        long retryAfterSeconds,
        boolean failOpen
) {
    public static RateLimitDecision allowed(int limit, int remaining, long resetEpochSeconds) {
        return new RateLimitDecision(true, limit, Math.max(0, remaining), resetEpochSeconds, 0L, false);
    }

    public static RateLimitDecision rejected(int limit, long resetEpochSeconds, long retryAfterSeconds) {
        return new RateLimitDecision(false, limit, 0, resetEpochSeconds, Math.max(1L, retryAfterSeconds), false);
    }

    public static RateLimitDecision failOpen(int limit) {
        return new RateLimitDecision(true, limit, limit, 0L, 0L, true);
    }
}
