package com.example.demo.cache;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Enables shared technology-agnostic read-cache properties regardless of the active
 * {@code app.cache.store} adapter ({@code redis}, {@code noop}, or future providers).
 */
@Configuration
@EnableConfigurationProperties(ReadCacheTtlProperties.class)
public class ReadCacheConfig {
}
