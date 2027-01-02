package com.example.demo.tracing.infrastructure.micrometer;

import io.lettuce.core.tracing.MicrometerTracing;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.data.redis.autoconfigure.ClientResourcesBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Enables Lettuce Redis client spans linked to the active Micrometer/OpenTelemetry trace
 * so cache, rate-limit, revocation, OTP, and SSE Pub/Sub calls appear in Grafana Tempo.
 */
@Configuration
public class TracingConfig {

    @Bean
    ClientResourcesBuilderCustomizer lettuceTracingCustomizer(
            ObjectProvider<ObservationRegistry> observationRegistryProvider) {
        return builder -> {
            ObservationRegistry registry = observationRegistryProvider.getIfAvailable();
            if (registry != null) {
                builder.tracing(new MicrometerTracing(registry, "redis"));
            }
        };
    }
}
