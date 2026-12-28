package com.example.demo.notifications;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.infrastructure.redis.RedisSseConnectionRegistry;
import com.example.demo.notifications.infrastructure.redis.RedisSseEventPublisher;
import com.example.demo.notifications.infrastructure.redis.RedisSseMessageListener;
import com.example.demo.notifications.infrastructure.redis.SseRedisProperties;
import com.example.demo.notifications.service.NotificationSseBroker;
import com.example.demo.notifications.sse.LocalSseEmitterStore;
import com.example.demo.notifications.sse.SseMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying Resilience4j circuit breaker short-circuiting and
 * epoch-based automatic reconciliation across replicas after a silent Redis restart.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class RedisSseResilienceIntegrationTest {

    private static final UUID ALICE = UUID.fromString("01f11800-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11800-0000-7000-8000-00000000b0b0");
    private static final UUID PROJECT = UUID.fromString("01f11800-0000-7000-8000-00000000a11d");
    private static final DefaultRedisScript<Long> NUMSUB_SCRIPT = new DefaultRedisScript<>(
            "return redis.call('PUBSUB', 'NUMSUB', ARGV[1])[2]", Long.class);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private NotificationSseBroker replicaA;
    @Autowired
    @Qualifier("sseRedisCircuitBreaker")
    private CircuitBreaker sseRedisCircuitBreaker;
    @Autowired
    private RedisConnectionFactory redisConnectionFactory;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SseRedisProperties redisProperties;

    private List<RecordingSseEmitter> replicaBEmitters;
    private NotificationSseBroker replicaB;
    private RedisMessageListenerContainer replicaBListenerContainer;

    @BeforeEach
    void setUp() throws Exception {
        sseRedisCircuitBreaker.reset();
        replicaA.closeAll();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        insertUser(ALICE, "Alice", "alice@example.com");
        insertUser(BOB, "Bob", "bob@example.com");
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Resilience SSE', 'desc', 'IN_PROGRESS', 'MEDIUM', current_date, current_date + 10, 'RSL')""",
                PROJECT);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", PROJECT, ALICE);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, BOB);

        replicaBEmitters = new CopyOnWriteArrayList<>();
        SseMetrics replicaBMetrics = new SseMetrics(new SimpleMeterRegistry());
        LocalSseEmitterStore replicaBStore = new LocalSseEmitterStore(replicaBMetrics, timeout -> {
            RecordingSseEmitter emitter = new RecordingSseEmitter(timeout);
            replicaBEmitters.add(emitter);
            return emitter;
        });
        CircuitBreaker replicaBCircuitBreaker = CircuitBreaker.ofDefaults("sse-redis-resilience-b");
        RedisSseEventPublisher replicaBPublisher = new RedisSseEventPublisher(
                redisTemplate, objectMapper, redisProperties, replicaBMetrics, replicaBCircuitBreaker
        );
        RedisSseConnectionRegistry replicaBRegistry = new RedisSseConnectionRegistry(
                redisTemplate, redisProperties, replicaBCircuitBreaker
        );
        replicaB = new NotificationSseBroker(
                replicaBStore, replicaBPublisher, replicaBRegistry, replicaBMetrics
        );
        RedisSseMessageListener replicaBListener = new RedisSseMessageListener(
                replicaBStore, objectMapper, redisProperties, replicaBMetrics
        );

        SseRedisProperties.Channels channels = redisProperties.channels();
        replicaBListenerContainer = new RedisMessageListenerContainer();
        replicaBListenerContainer.setConnectionFactory(redisConnectionFactory);
        replicaBListenerContainer.addMessageListener(
                replicaBListener,
                List.of(
                        new ChannelTopic(channels.notifications()),
                        new ChannelTopic(channels.comments()),
                        new ChannelTopic(channels.evictions())
                )
        );
        replicaBListenerContainer.afterPropertiesSet();
        replicaBListenerContainer.start();
        awaitSubscribers(channels.notifications(), 2);
        awaitSubscribers(channels.evictions(), 2);
    }

    @AfterEach
    void tearDown() {
        sseRedisCircuitBreaker.reset();
        if (replicaB != null) {
            replicaB.closeAll();
        }
        if (replicaBListenerContainer != null) {
            replicaBListenerContainer.stop();
            try {
                replicaBListenerContainer.destroy();
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
        }
        replicaA.closeAll();
    }

    @Test
    void circuitBreakerOpensAndShortCircuitsToLocalFallback() throws Exception {
        long notPermittedBefore = sseRedisCircuitBreaker.getMetrics().getNumberOfNotPermittedCalls();

        sseRedisCircuitBreaker.transitionToOpenState();
        MvcResult stream = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        NotificationResponse payload = new NotificationResponse(
                UUID.randomUUID(),
                NotificationType.TASK_ASSIGNED,
                "Short-circuit local push",
                "Served while circuit OPEN",
                ALICE,
                "Alice",
                PROJECT,
                UUID.randomUUID(),
                null,
                false,
                null,
                Instant.now()
        );
        replicaA.onNotificationPush(new NotificationPushEvent(BOB, payload));

        assertThat(sseRedisCircuitBreaker.getMetrics().getNumberOfNotPermittedCalls())
                .isGreaterThan(notPermittedBefore);
        assertThat(stream.getResponse().getContentAsString())
                .contains("event:notification")
                .contains("Short-circuit local push");
    }

    @Test
    void silentRedisRestartTriggersReconciliationAcrossReplicasAndResync() throws Exception {
        MvcResult firstOnReplicaA = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());
        replicaB.subscribe(BOB);
        RecordingSseEmitter bobOnReplicaB = replicaBEmitters.getFirst();

        // Simulate silent Redis restart: epoch and connection registry keys disappear.
        String prefix = redisProperties.keyPrefix();
        redisTemplate.delete(List.of(
                prefix + ":epoch",
                prefix + ":connections:" + BOB,
                prefix + ":seq:" + BOB
        ));

        // Heartbeats detect missing epoch, re-register live tabs, and emit event:resync.
        replicaA.sendHeartbeats();
        replicaB.sendHeartbeats();

        assertThat(redisTemplate.opsForValue().get(prefix + ":epoch")).isNotBlank();
        assertThat(redisTemplate.opsForZSet().zCard(prefix + ":connections:" + BOB)).isEqualTo(3L);
        assertThat(firstOnReplicaA.getResponse().getContentAsString())
                .contains("event:resync")
                .contains("redis_recovered");
        assertThat(bobOnReplicaB.joined())
                .contains("resync")
                .contains("redis_recovered");

        // Global 3-tab cap is enforced again: 4th tab on Replica B evicts oldest tab on Replica A.
        replicaB.subscribe(BOB);
        awaitCondition(() -> replicaA.activeConnectionCount(BOB) == 1,
                "Expected Replica A activeConnectionCount to drop to 1 after post-recovery eviction");
        assertThat(firstOnReplicaA.getResponse().getContentAsString())
                .contains("event:replaced")
                .contains("max_connections_exceeded");
    }

    private void awaitSubscribers(String channel, long expectedMin) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
        while (Instant.now().isBefore(deadline)) {
            Long count = redisTemplate.execute(NUMSUB_SCRIPT, List.of(), channel);
            if (count != null && count >= expectedMin) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for " + expectedMin + " Redis subscribers on channel " + channel);
    }

    private static void awaitCondition(Check check, String message) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
        while (Instant.now().isBefore(deadline)) {
            if (check.test()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError(message);
    }

    @FunctionalInterface
    private interface Check {
        boolean test();
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(builder -> builder.subject(userId.toString()));
    }

    private void insertUser(UUID id, String username, String email) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', 'USER', true)""", id, username, email);
    }

    static final class RecordingSseEmitter extends SseEmitter {
        final List<String> frames = new CopyOnWriteArrayList<>();

        RecordingSseEmitter(long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) {
            StringBuilder sb = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                sb.append(part.getData());
            }
            frames.add(sb.toString());
        }

        @Override
        public void complete() {
            // No-op in test double
        }

        String joined() {
            return String.join("\n", frames);
        }
    }
}
