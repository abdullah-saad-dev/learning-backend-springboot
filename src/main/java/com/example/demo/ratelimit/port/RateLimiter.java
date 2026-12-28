package com.example.demo.ratelimit.port;

/**
 * Narrow, technology-agnostic port for distributed rate limiting.
 * Implementations honor the same contract: return {@link RateLimitDecision#failOpen(int)}
 * when a non-fatal backing store failure occurs.
 */
public interface RateLimiter {

    RateLimitDecision consume(String key, RateLimitPolicy policy);
}
