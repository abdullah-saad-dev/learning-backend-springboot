package com.example.demo;

import com.example.demo.notifications.service.NotificationSseBroker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class ObservabilityApiTest {

    private static final UUID ALICE = UUID.fromString("01f11500-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11500-0000-7000-8000-00000000b0b0");
    private static final UUID ADMIN = UUID.fromString("01f11500-0000-7000-8000-00000000ad31");
    private static final UUID PROJECT = UUID.fromString("01f11500-0000-7000-8000-00000000a11d");
    private static final UUID TASK = UUID.fromString("01f11500-0000-7000-8000-00000000a11e");

    @Autowired
    private MockMvc mvc;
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

    @BeforeEach
    void setUp() {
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
        sseBroker.closeAll();
    }

    @Test
    void healthReportsDegradedHttp200WithoutLeakingDetailsToNonAdmins() throws Exception {
        // Healthy: public & ROLE_USER see UP without components; ADMIN sees full breakdown
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(BOB, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(ADMIN, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.db.status").value("UP"))
                .andExpect(jsonPath("$.components.sseRedis.status").value("UP"))
                .andExpect(jsonPath("$.components.sseRedis.details.mode").value("redis"))
                .andExpect(jsonPath("$.components.sseRedis.details.circuitState").value("CLOSED"))
                .andExpect(jsonPath("$.components.avatarStorage.status").value("UP"))
                .andExpect(jsonPath("$.components.avatarStorage.details.circuitState").value("CLOSED"));
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(1.0);

        // Open circuit: app stays HTTP 200 DEGRADED; only ADMIN sees sseRedis details
        sseRedisCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(0.0);

        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(BOB, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(ADMIN, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components.sseRedis.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components.sseRedis.details.mode").value("local-fallback"))
                .andExpect(jsonPath("$.components.sseRedis.details.circuitState").value("OPEN"));

        sseRedisCircuitBreaker.reset();
        assertThat(meterRegistry.get("sse.redis.health").gauge().value()).isEqualTo(1.0);

        // Open avatar storage circuit: app stays HTTP 200 DEGRADED; only ADMIN sees avatarStorage details
        avatarStorageCircuitBreaker.transitionToOpenState();
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(0.0);

        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(BOB, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health").with(asRole(ADMIN, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components.avatarStorage.status").value("DEGRADED"))
                .andExpect(jsonPath("$.components.avatarStorage.details.circuitState").value("OPEN"));

        avatarStorageCircuitBreaker.reset();
        assertThat(meterRegistry.get("storage.avatars.health").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void actuatorMetricsAndPrometheusRequireAdminWhileHealthStaysPublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/info")).andExpect(status().isOk());

        for (String endpoint : new String[]{"/actuator/metrics", "/actuator/metrics/sse.emitters.active", "/actuator/prometheus"}) {
            mvc.perform(get(endpoint))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(endpoint).with(asRole(BOB, "ROLE_USER")))
                    .andExpect(status().isForbidden());
            mvc.perform(get(endpoint).with(asRole(ADMIN, "ROLE_ADMIN")))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void customApplicationMetricsTrackSseCommentsAndNotificationsAndScrapeInPrometheusFormat() throws Exception {
        double commentsBefore = meterRegistry.get("comments.created").counter().count();
        double mentionsBefore = meterRegistry.get("notifications.created").tag("type", "task_mentioned").counter().count();

        sseBroker.subscribe(BOB);

        mvc.perform(get("/actuator/metrics/sse.emitters.active").with(asRole(ADMIN, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.measurements[0].value").value(1.0));

        mvc.perform(post("/api/tasks/{taskId}/comments", TASK)
                        .with(asRole(ALICE, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Hey @Bob please check the new metrics"}"""))
                .andExpect(status().isCreated());

        assertThat(meterRegistry.get("comments.created").counter().count()).isEqualTo(commentsBefore + 1.0);
        assertThat(meterRegistry.get("notifications.created").tag("type", "task_mentioned").counter().count())
                .isEqualTo(mentionsBefore + 1.0);

        MvcResult prometheusResult = mvc.perform(get("/actuator/prometheus").with(asRole(ADMIN, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andReturn();
        String scrape = prometheusResult.getResponse().getContentAsString();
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
                .contains("resilience4j_circuitbreaker_state")
                .contains("resilience4j_circuitbreaker_not_permitted_calls_total")
                .contains("notifications_total")
                .contains("comments_total")
                .contains("notifications_email_sent_total")
                .contains("notifications_email_failures_total")
                .contains("sweep_deleted_total");
    }

    private static RequestPostProcessor asRole(UUID userId, String role) {
        return jwt()
                .jwt(builder -> builder.subject(userId.toString()))
                .authorities(new SimpleGrantedAuthority(role));
    }

    private void insertUser(UUID id, String username, String email, String role) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', ?, true)""", id, username, email, role);
    }
}
