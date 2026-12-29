package com.example.demo.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed settings governing automated monthly range partition lifecycle for {@code audit_logs}.
 */
@ConfigurationProperties(prefix = "app.audit.partitions")
public record AuditPartitionProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("3") int monthsAhead
) {
    public AuditPartitionProperties {
        monthsAhead = Math.max(monthsAhead, 1);
    }
}
