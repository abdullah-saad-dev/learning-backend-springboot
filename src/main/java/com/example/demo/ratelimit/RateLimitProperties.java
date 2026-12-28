package com.example.demo.ratelimit;

import com.example.demo.ratelimit.port.RateLimitPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Strongly-typed configuration for distributed request rate limiting.
 */
@ConfigurationProperties(prefix = "app.ratelimit")
public record RateLimitProperties(
        Boolean enabled,
        Boolean trustPrivateProxies,
        Tier auth,
        Tier api
) {
    public RateLimitProperties {
        if (enabled == null) {
            enabled = true;
        }
        if (trustPrivateProxies == null) {
            trustPrivateProxies = true;
        }
        if (auth == null) {
            auth = new Tier(10, 10, Duration.ofMinutes(1));
        }
        if (api == null) {
            api = new Tier(60, 10, Duration.ofSeconds(1));
        }
    }

    public record Tier(
            Integer capacity,
            Integer refillTokens,
            Duration refillPeriod
    ) {
        public Tier {
            if (capacity == null || capacity < 1) {
                capacity = 10;
            }
            if (refillTokens == null || refillTokens < 1) {
                refillTokens = 10;
            }
            if (refillPeriod == null || refillPeriod.toMillis() <= 0) {
                refillPeriod = Duration.ofMinutes(1);
            }
        }

        public RateLimitPolicy toPolicy(String tierName) {
            return new RateLimitPolicy(tierName, capacity, refillTokens, refillPeriod);
        }
    }
}
