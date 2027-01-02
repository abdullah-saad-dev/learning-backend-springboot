package com.example.demo.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Technology-agnostic safety-net TTLs for cached read namespaces so domain services
 * never depend on Redis-specific configuration properties.
 */
@ConfigurationProperties(prefix = "app.cache.ttl")
public record ReadCacheTtlProperties(
        Duration userProfile,
        Duration projectRole,
        Duration projectMembers,
        Double jitterRatio
) {
    public ReadCacheTtlProperties {
        if (userProfile == null || userProfile.isZero() || userProfile.isNegative()) {
            userProfile = Duration.ofMinutes(10);
        }
        if (projectRole == null || projectRole.isZero() || projectRole.isNegative()) {
            projectRole = Duration.ofMinutes(5);
        }
        if (projectMembers == null || projectMembers.isZero() || projectMembers.isNegative()) {
            projectMembers = Duration.ofMinutes(5);
        }
        if (jitterRatio == null) {
            jitterRatio = 0.10;
        } else {
            jitterRatio = Math.min(Math.max(jitterRatio, 0.0), 0.5);
        }
    }

    public double effectiveJitterRatio() {
        return jitterRatio != null ? jitterRatio : 0.10;
    }
}
