package com.example.demo;

import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.service.JwtService;
import com.example.demo.notifications.service.NotificationSseBroker;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0"
)
@Import(PostgresTestContainer.class)
class ObservabilityApiTest {

    private static final UUID ALICE = UUID.fromString("01f11500-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11500-0000-7000-8000-00000000b0b0");
    private static final UUID ADMIN = UUID.fromString("01f11500-0000-7000-8000-00000000ad31");
    private static final UUID PROJECT = UUID.fromString("01f11500-0000-7000-8000-00000000a11d");
    private static final UUID TASK = UUID.fromString("01f11500-0000-7000-8000-00000000a11e");

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @LocalServerPort
    private int serverPort;
    @LocalManagementPort
    private int managementPort;

    @Autowired
    private JwtService jwtService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private NotificationSseBroker sseBroker;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    @Qualifier("sseRedisCircuitBreaker")
    private CircuitBreaker sseRedisCircuitBreaker;
    @Autowired
    @Qualifier("avatarStorageCircuitBreaker")
    private CircuitBreaker avatarStorageCircuitBreaker;
    @Autowired
    @Qualifier("authRevocationCircuitBreaker")
    private CircuitBreaker authRevocationCircuitBreaker;
    @Autowired
    @Qualifier("rateLimiterCircuitBreaker")
    private CircuitBreaker rateLimiterCircuitBreaker;
    @Autowired
    @Qualifier("outboxKafkaCircuitBreaker")
    private CircuitBreaker outboxKafkaCircuitBreaker;
    @Autowired
    @Qualifier("otpRedisCircuitBreaker")
    private CircuitBreaker otpRedisCircuitBreaker;
    @Autowired
    @Qualifier("readCacheCircuitBreaker")
    private CircuitBreaker readCacheCircuitBreaker;

    @BeforeEach
    void setUp() {
        sseRedisCircuitBreaker.reset();
        avatarStorageCircuitBreaker.reset();
        authRevocationCircuitBreaker.reset();
        rateLimiterCircuitBreaker.reset();
        outboxKafkaCircuitBreaker.reset();
        otpRedisCircuitBreaker.reset();
        readCacheCircuitBreaker.reset();
        sseBroker.closeAll();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        insertUser(ALICE, "Alice", "alice@example.com", "USER");
        insertUser(BOB, "Bob", "bob@example.com", "USER");
        insertUser(ADMIN, "Admin", "admin@example.com", "ADMIN");
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Observability', 'desc', 'IN_PROGRESS', 'MEDIUM', current_date, current_date + 10, 'OBS')""",
                PROJECT);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", PROJECT, ALICE);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, BOB);
        jdbc.update("""
                insert into tasks (id, project_id, title, status, priority, task_number)
                values (?, ?, 'Verify metrics', 'TODO', 'MEDIUM', 1)""",
                TASK, PROJECT);
    }

    @AfterEach
    void tearDown() {
        sseRedisCircuitBreaker.reset();
        avatarStorageCircuitBreaker.reset();
        authRevocationCircuitBreaker.reset();
        rateLimiterCircuitBreaker.reset();
        outboxKafkaCircuitBreaker.reset();
        otpRedisCircuitBreaker.reset();
        readCacheCircuitBreaker.reset();
        sseBroker.closeAll();
    }

    @Test
    void healthReportsDegradedHttp200WithoutLeakingDetailsToNonAdmins() throws Exception {
        String userToken = tokenFor(BOB, Role.USER);
        String adminToken = tokenFor(ADMIN, Role.ADMIN);

        // Healthy: public & ROLE_USER see UP without components; ADMIN sees full breakdown
        HttpResponse<String> pubUp = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubUp.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubUp.body(), "$.status")).isEqualTo("UP");
        assertThat(pubUp.body()).doesNotContain("\"components\"");

        HttpResponse<String> userUp = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userUp.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userUp.body(), "$.status")).isEqualTo("UP");
        assertThat(userUp.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminUp = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminUp.statusCode()).isEqualTo(200);
        DocumentContext adminUpDoc = JsonPath.parse(adminUp.body());
        assertThat(adminUpDoc.<String>read("$.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.db.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.sseRedis.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.sseRedis.details.mode")).isEqualTo("redis");
        assertThat(adminUpDoc.<String>read("$.components.sseRedis.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.avatarStorage.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.avatarStorage.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.authRevocation.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.authRevocation.details.mode")).isEqualTo("redis");
        assertThat(adminUpDoc.<String>read("$.components.authRevocation.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.rateLimiter.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.rateLimiter.details.mode")).isEqualTo("redis");
        assertThat(adminUpDoc.<String>read("$.components.rateLimiter.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.outboxKafka.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.outboxKafka.details.mode")).isEqualTo("kafka");
        assertThat(adminUpDoc.<String>read("$.components.outboxKafka.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.otpRedis.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.otpRedis.details.mode")).isEqualTo("redis");
        assertThat(adminUpDoc.<String>read("$.components.otpRedis.details.circuitState")).isEqualTo("CLOSED");
        assertThat(adminUpDoc.<String>read("$.components.readCache.status")).isEqualTo("UP");
        assertThat(adminUpDoc.<String>read("$.components.readCache.details.mode")).isEqualTo("redis");
        assertThat(adminUpDoc.<String>read("$.components.readCache.details.circuitState")).isEqualTo("CLOSED");
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("auth.revocation.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("ratelimit.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("outbox.kafka.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("auth.otp.store.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("cache.health").gauge().value()).isEqualTo(1.0);

        // Open Redis circuit: app stays HTTP 200 DEGRADED; only ADMIN sees sseRedis details
        sseRedisCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubRedisDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubRedisDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubRedisDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubRedisDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> userRedisDown = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userRedisDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userRedisDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(userRedisDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminRedisDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminRedisDown.statusCode()).isEqualTo(200);
        DocumentContext adminRedisDoc = JsonPath.parse(adminRedisDown.body());
        assertThat(adminRedisDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminRedisDoc.<String>read("$.components.sseRedis.status")).isEqualTo("DEGRADED");
        assertThat(adminRedisDoc.<String>read("$.components.sseRedis.details.mode")).isEqualTo("local-fallback");
        assertThat(adminRedisDoc.<String>read("$.components.sseRedis.details.circuitState")).isEqualTo("OPEN");

        sseRedisCircuitBreaker.reset();
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(1.0);

        // Open avatar storage circuit: app stays HTTP 200 DEGRADED; only ADMIN sees avatarStorage details
        avatarStorageCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubStorageDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubStorageDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubStorageDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubStorageDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> userStorageDown = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userStorageDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userStorageDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(userStorageDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminStorageDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminStorageDown.statusCode()).isEqualTo(200);
        DocumentContext adminStorageDoc = JsonPath.parse(adminStorageDown.body());
        assertThat(adminStorageDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminStorageDoc.<String>read("$.components.avatarStorage.status")).isEqualTo("DEGRADED");
        assertThat(adminStorageDoc.<String>read("$.components.avatarStorage.details.circuitState")).isEqualTo("OPEN");

        avatarStorageCircuitBreaker.reset();
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(1.0);

        // Open auth revocation circuit: app stays HTTP 200 DEGRADED; only ADMIN sees authRevocation details
        authRevocationCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("auth.revocation.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubAuthDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubAuthDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubAuthDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubAuthDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminAuthDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminAuthDown.statusCode()).isEqualTo(200);
        DocumentContext adminAuthDoc = JsonPath.parse(adminAuthDown.body());
        assertThat(adminAuthDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminAuthDoc.<String>read("$.components.authRevocation.status")).isEqualTo("DEGRADED");
        assertThat(adminAuthDoc.<String>read("$.components.authRevocation.details.mode")).isEqualTo("fail-open");
        assertThat(adminAuthDoc.<String>read("$.components.authRevocation.details.circuitState")).isEqualTo("OPEN");

        authRevocationCircuitBreaker.reset();
        assertThat(meterRegistry.get("auth.revocation.health").gauge().value()).isEqualTo(1.0);

        // Open rate limiter circuit: app stays HTTP 200 DEGRADED; only ADMIN sees rateLimiter details
        rateLimiterCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("ratelimit.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubRateLimitDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubRateLimitDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubRateLimitDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubRateLimitDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> userRateLimitDown = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userRateLimitDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userRateLimitDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(userRateLimitDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminRateLimitDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminRateLimitDown.statusCode()).isEqualTo(200);
        DocumentContext adminRateLimitDoc = JsonPath.parse(adminRateLimitDown.body());
        assertThat(adminRateLimitDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminRateLimitDoc.<String>read("$.components.rateLimiter.status")).isEqualTo("DEGRADED");
        assertThat(adminRateLimitDoc.<String>read("$.components.rateLimiter.details.mode")).isEqualTo("fail-open");
        assertThat(adminRateLimitDoc.<String>read("$.components.rateLimiter.details.circuitState")).isEqualTo("OPEN");

        rateLimiterCircuitBreaker.reset();
        assertThat(meterRegistry.get("ratelimit.health").gauge().value()).isEqualTo(1.0);

        // Open outbox Kafka circuit: app stays HTTP 200 DEGRADED; only ADMIN sees outboxKafka details
        outboxKafkaCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("outbox.kafka.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubKafkaDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubKafkaDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubKafkaDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubKafkaDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminKafkaDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminKafkaDown.statusCode()).isEqualTo(200);
        DocumentContext adminKafkaDoc = JsonPath.parse(adminKafkaDown.body());
        assertThat(adminKafkaDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminKafkaDoc.<String>read("$.components.outboxKafka.status")).isEqualTo("DEGRADED");
        assertThat(adminKafkaDoc.<String>read("$.components.outboxKafka.details.mode")).isEqualTo("outbox-pending");
        assertThat(adminKafkaDoc.<String>read("$.components.outboxKafka.details.circuitState")).isEqualTo("OPEN");

        outboxKafkaCircuitBreaker.reset();
        assertThat(meterRegistry.get("outbox.kafka.health").gauge().value()).isEqualTo(1.0);

        // Open OTP Redis circuit: app stays HTTP 200 DEGRADED; only ADMIN sees otpRedis details
        otpRedisCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("auth.otp.store.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubOtpDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubOtpDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubOtpDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubOtpDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> userOtpDown = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userOtpDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userOtpDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(userOtpDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminOtpDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminOtpDown.statusCode()).isEqualTo(200);
        DocumentContext adminOtpDoc = JsonPath.parse(adminOtpDown.body());
        assertThat(adminOtpDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminOtpDoc.<String>read("$.components.otpRedis.status")).isEqualTo("DEGRADED");
        assertThat(adminOtpDoc.<String>read("$.components.otpRedis.details.mode")).isEqualTo("unavailable");
        assertThat(adminOtpDoc.<String>read("$.components.otpRedis.details.circuitState")).isEqualTo("OPEN");

        otpRedisCircuitBreaker.reset();
        assertThat(meterRegistry.get("auth.otp.store.health").gauge().value()).isEqualTo(1.0);

        // Open read cache circuit: app stays HTTP 200 DEGRADED; only ADMIN sees readCache details
        readCacheCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("cache.health").gauge().value()).isEqualTo(0.0);

        HttpResponse<String> pubCacheDown = get(mgmtUrl("/actuator/health"), null);
        assertThat(pubCacheDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(pubCacheDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(pubCacheDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> userCacheDown = get(mgmtUrl("/actuator/health"), userToken);
        assertThat(userCacheDown.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(userCacheDown.body(), "$.status")).isEqualTo("DEGRADED");
        assertThat(userCacheDown.body()).doesNotContain("\"components\"");

        HttpResponse<String> adminCacheDown = get(mgmtUrl("/actuator/health"), adminToken);
        assertThat(adminCacheDown.statusCode()).isEqualTo(200);
        DocumentContext adminCacheDoc = JsonPath.parse(adminCacheDown.body());
        assertThat(adminCacheDoc.<String>read("$.status")).isEqualTo("DEGRADED");
        assertThat(adminCacheDoc.<String>read("$.components.readCache.status")).isEqualTo("DEGRADED");
        assertThat(adminCacheDoc.<String>read("$.components.readCache.details.mode")).isEqualTo("db-fallback");
        assertThat(adminCacheDoc.<String>read("$.components.readCache.details.circuitState")).isEqualTo("OPEN");

        readCacheCircuitBreaker.reset();
        assertThat(meterRegistry.get("cache.health").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void prometheusIsIsolatedOnManagementPortWhileMetricsRequireAdmin() throws Exception {
        String userToken = tokenFor(BOB, Role.USER);
        String adminToken = tokenFor(ADMIN, Role.ADMIN);

        assertThat(serverPort).isNotEqualTo(managementPort);

        // Main app port must NOT expose /actuator/prometheus unauthenticated or even to admins
        assertThat(get(appUrl("/actuator/prometheus"), null).statusCode()).isEqualTo(401);
        assertThat(get(appUrl("/actuator/prometheus"), adminToken).statusCode()).isEqualTo(404);

        // Management port serves health, info, and prometheus scrape without a JWT
        assertThat(get(mgmtUrl("/actuator/health"), null).statusCode()).isEqualTo(200);
        assertThat(get(mgmtUrl("/actuator/info"), null).statusCode()).isEqualTo(200);
        assertThat(get(mgmtUrl("/actuator/prometheus"), null).statusCode()).isEqualTo(200);

        // Detailed /actuator/metrics endpoints stay restricted to ROLE_ADMIN
        for (String endpoint : new String[]{"/actuator/metrics", "/actuator/metrics/sse.emitters.active"}) {
            assertThat(get(mgmtUrl(endpoint), null).statusCode()).isEqualTo(401);
            assertThat(get(mgmtUrl(endpoint), userToken).statusCode()).isEqualTo(403);
            assertThat(get(mgmtUrl(endpoint), adminToken).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void customApplicationMetricsTrackSseCommentsAndNotificationsAndScrapeInPrometheusFormat() throws Exception {
        String aliceToken = tokenFor(ALICE, Role.USER);
        String adminToken = tokenFor(ADMIN, Role.ADMIN);

        double commentsBefore = meterRegistry.get("comments.created").counter().count();
        double mentionsBefore = meterRegistry.get("notifications.created").tag("type", "task_mentioned").counter().count();

        sseBroker.subscribe(BOB);

        HttpResponse<String> gaugeRes = get(mgmtUrl("/actuator/metrics/sse.emitters.active"), adminToken);
        assertThat(gaugeRes.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<Double>read(gaugeRes.body(), "$.measurements[0].value")).isEqualTo(1.0);

        HttpResponse<String> commentRes = postJson(
                appUrl("/api/tasks/" + TASK + "/comments"),
                aliceToken,
                """
                        {"body":"Hey @Bob please check the new metrics"}"""
        );
        assertThat(commentRes.statusCode()).isEqualTo(201);

        assertThat(meterRegistry.get("comments.created").counter().count()).isEqualTo(commentsBefore + 1.0);
        assertThat(meterRegistry.get("notifications.created").tag("type", "task_mentioned").counter().count())
                .isEqualTo(mentionsBefore + 1.0);

        HttpResponse<String> prometheusResult = get(mgmtUrl("/actuator/prometheus"), null);
        assertThat(prometheusResult.statusCode()).isEqualTo(200);
        String scrape = prometheusResult.body();
        assertThat(scrape)
                .contains("sse_emitters_active")
                .contains("sse_emitters_users_active")
                .contains("sse_redis_published_total")
                .contains("sse_redis_received_total")
                .contains("sse_redis_publish_errors_total")
                .contains("sse_redis_receive_errors_total")
                .contains("sse_redis_registry_errors_total")
                .contains("sse_redis_reconciliations_total")
                .contains("sse_redis_health")
                .contains("storage_avatars_uploads_total")
                .contains("storage_avatars_deletes_total")
                .contains("storage_avatars_rejected_total")
                .contains("storage_avatars_errors_total")
                .contains("storage_avatars_health")
                .contains("auth_jwt_revocations_total")
                .contains("auth_jwt_revoked_rejected_total")
                .contains("auth_revocation_fail_open_total")
                .contains("auth_revocation_errors_total")
                .contains("auth_revocation_health")
                .contains("auth_otp_sent_total")
                .contains("auth_otp_send_failures_total")
                .contains("auth_otp_verified_total")
                .contains("auth_otp_invalid_total")
                .contains("auth_otp_lockouts_total")
                .contains("auth_otp_store_errors_total")
                .contains("auth_otp_store_health")
                .contains("cache_requests_total")
                .contains("cache_evictions_total")
                .contains("cache_coalesced_total")
                .contains("cache_health")
                .contains("auth_account_deleted_processed_total")
                .contains("auth_account_deleted_deduplicated_total")
                .contains("auth_account_deleted_retries_total")
                .contains("auth_account_deleted_failures_total")
                .contains("ratelimit_requests_total")
                .contains("ratelimit_errors_total")
                .contains("ratelimit_health")
                .contains("resilience4j_circuitbreaker_state")
                .contains("resilience4j_circuitbreaker_not_permitted_calls_total")
                .contains("http_server_requests_seconds_bucket")
                .contains("notifications_total")
                .contains("comments_total")
                .contains("notifications_email_sent_total")
                .contains("notifications_email_failures_total")
                .contains("notifications_email_deduplicated_total")
                .contains("outbox_kafka_published_total")
                .contains("outbox_kafka_publish_errors_total")
                .contains("outbox_kafka_dlt_total")
                .contains("outbox_kafka_health")
                .contains("audit_partitions_active")
                .contains("audit_partitions_total")
                .contains("audit_partitions_dropped_total")
                .contains("sweep_deleted_total");
    }

    private String appUrl(String path) {
        return "http://localhost:" + serverPort + path;
    }

    private String mgmtUrl(String path) {
        return "http://localhost:" + managementPort + path;
    }

    private String tokenFor(UUID userId, Role role) {
        return jwtService.generateToken(User.builder().id(userId).role(role).build());
    }

    private HttpResponse<String> get(String url, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).GET();
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String url, String bearerToken, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void insertUser(UUID id, String username, String email, String role) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', ?, true)""", id, username, email, role);
    }
}
