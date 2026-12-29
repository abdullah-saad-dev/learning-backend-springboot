package com.example.demo.audit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Enables {@link AuditPartitionProperties} binding without relying on classpath scanning.
 */
@Configuration
@EnableConfigurationProperties(AuditPartitionProperties.class)
public class AuditPartitionConfig {
}
