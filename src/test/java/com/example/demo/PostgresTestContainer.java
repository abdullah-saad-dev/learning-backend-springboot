package com.example.demo;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One Postgres container, shared by every test class that imports this.
 * <p>
 * The container starts empty: Flyway owns the schema, so it applies the real migration chain
 * from {@code db/migration} on context start, exactly as it does in production. Seeding the
 * container with an init script instead would create the tables behind Flyway's back, leaving
 * it to find a populated database with no {@code flyway_schema_history} - and fail. The payoff
 * is that every test run now proves the migrations apply cleanly and in order, and
 * {@code ddl-auto=validate} then checks the entities against whatever they produced, so a
 * column an entity expects and a migration forgets fails the build here rather than at deployment.
 * <p>
 * {@code @ServiceConnection} supplies the datasource directly as a bean, which outranks the
 * {@code spring.datasource.*} values imported from secrets.env. Tests therefore never touch a
 * developer's local database, and need no credentials on CI.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestContainer {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:18-alpine");
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    GenericContainer<?> redis() {
        return new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                .withExposedPorts(6379);
    }

    @Bean
    DynamicPropertyRegistrar redisProperties(GenericContainer<?> redis) {
        return registry -> {
            registry.add("spring.data.redis.host", redis::getHost);
            registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        };
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    GenericContainer<?> minio() {
        return new GenericContainer<>(DockerImageName.parse("cgr.dev/chainguard/minio:latest"))
                .withEnv("MINIO_ROOT_USER", "minioadmin")
                .withEnv("MINIO_ROOT_PASSWORD", "minioadmin")
                .withCommand("server", "/data")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000).forStatusCode(200));
    }

    @Bean
    DynamicPropertyRegistrar minioProperties(GenericContainer<?> minio) {
        return registry -> {
            registry.add("app.storage.s3.endpoint",
                    () -> "http://" + minio.getHost() + ":" + minio.getMappedPort(9000));
            registry.add("app.storage.s3.access-key", () -> "minioadmin");
            registry.add("app.storage.s3.secret-key", () -> "minioadmin");
            registry.add("app.storage.s3.bucket", () -> "managable-avatars-test");
        };
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    KafkaContainer kafka() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka-native:latest"));
    }

    @Bean
    DynamicPropertyRegistrar kafkaProperties(KafkaContainer kafka) {
        return registry -> registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Bean
    DynamicPropertyRegistrar rateLimitTestDefaults(Environment environment) {
        return registry -> {
            if (Boolean.parseBoolean(environment.getProperty("app.ratelimit.test-strict", "false"))) {
                return;
            }
            registry.add("app.ratelimit.auth.capacity", () -> 10_000);
            registry.add("app.ratelimit.api.capacity", () -> 10_000);
        };
    }

    @Bean
    @Primary
    JavaMailSender testMailSender() {
        return new JavaMailSenderImpl() {
            @Override
            public void send(SimpleMailMessage simpleMessage) {
                // No-op in automated tests so tests never open external SMTP connections
            }

            @Override
            public void send(SimpleMailMessage... simpleMessages) {
                // No-op in automated tests
            }
        };
    }
}
