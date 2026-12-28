package com.example.demo.storage.infrastructure.s3;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;

import java.net.URI;
import java.time.Duration;

/**
 * Configures the AWS SDK v2 {@link S3Client} (pointing at MinIO locally or AWS S3 / R2 in prod)
 * and the {@code avatar-storage} Resilience4j circuit breaker.
 */
@Configuration
@EnableConfigurationProperties(S3StorageProperties.class)
public class S3StorageConfig {

    public static final String CIRCUIT_BREAKER_NAME = "avatar-storage";

    @Bean("avatarStorageCircuitBreaker")
    CircuitBreaker avatarStorageCircuitBreaker(CircuitBreakerRegistry registry,
                                               S3StorageProperties properties) {
        S3StorageProperties.CircuitBreaker cb = properties.circuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .minimumNumberOfCalls(cb.minimumNumberOfCalls())
                .slidingWindowSize(cb.slidingWindowSize())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(cb.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(cb.permittedNumberOfCallsInHalfOpenState())
                .build();
        return registry.circuitBreaker(CIRCUIT_BREAKER_NAME, config);
    }

    @Bean(destroyMethod = "close")
    S3Client s3Client(S3StorageProperties properties) {
        ClientOverrideConfiguration timeouts = ClientOverrideConfiguration.builder()
                .apiCallTimeout(Duration.ofSeconds(10))
                .apiCallAttemptTimeout(Duration.ofSeconds(5))
                .build();

        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .overrideConfiguration(timeouts)
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(properties.pathStyleAccess())
                        .build());

        if (properties.endpoint() != null && !properties.endpoint().isBlank()) {
            builder.endpointOverride(URI.create(properties.endpoint()));
        }

        if (hasStaticCredentials(properties)) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())
            ));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }

        return builder.build();
    }

    private static boolean hasStaticCredentials(S3StorageProperties properties) {
        return properties.accessKey() != null && !properties.accessKey().isBlank()
                && properties.secretKey() != null && !properties.secretKey().isBlank();
    }
}
