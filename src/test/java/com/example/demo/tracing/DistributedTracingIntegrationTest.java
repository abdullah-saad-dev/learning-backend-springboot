package com.example.demo.tracing;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.outbox.OutboxEvent;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxRelayService;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.tracing.port.TraceContextPropagator;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class, DistributedTracingIntegrationTest.TraceRecordingMailConfig.class})
class DistributedTracingIntegrationTest {

    private static final UUID ALICE = UUID.fromString("01f11b00-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11b00-0000-7000-8000-00000000b0b0");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private OutboxRelayService outboxRelayService;
    @Autowired
    private TraceRecordingMailSender mailSender;

    @BeforeEach
    void setUp() {
        mailSender.reset();
        jdbc.execute("truncate table processed_outbox_events, outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        jdbc.update("insert into users (id, username, email, password_hash, role, enabled) values (?, 'alice', 'alice@example.com', 'x', 'USER', true)", ALICE);
        jdbc.update("insert into users (id, username, email, password_hash, role, enabled) values (?, 'bob', 'bob@example.com', 'x', 'USER', true)", BOB);
    }

    @Test
    void httpRequestEmitsTraceIdHeaderAndHonorsInboundW3cTraceparent() throws Exception {
        MvcResult generated = mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andReturn();
        assertThat(generated.getResponse().getHeader("X-Trace-Id")).matches("^[0-9a-f]{32}$");

        String upstreamTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String traceparent = "00-" + upstreamTraceId + "-00f067aa0ba902b7-01";
        mvc.perform(get("/auth/me").with(as(ALICE))
                        .header("traceparent", traceparent))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", upstreamTraceId));
    }

    @Test
    void httpTaskAssignmentPersistsTraceparentInOutboxAndPropagatesToKafkaSmtpConsumer() throws Exception {
        String projectBody = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Trace Project","priority":"MEDIUM","status":"IN_PROGRESS"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(JsonPath.read(projectBody, "$.id"));

        mvc.perform(post("/api/projects/" + projectId + "/members").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());

        String expectedTraceId = "11112222333344445555666677778888";
        String traceparent = "00-" + expectedTraceId + "-0011223344556677-01";

        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Traced task","status":"TODO","assigneeId":"%s"}"""
                                .formatted(projectId, BOB)))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Trace-Id", expectedTraceId));

        List<OutboxEvent> taskEvents = outboxEventRepository.findAll().stream()
                .filter(e -> "TASK".equals(e.getAggregateType()))
                .toList();
        assertThat(taskEvents).hasSize(1);
        assertThat(taskEvents.getFirst().getTraceparent()).startsWith("00-" + expectedTraceId + "-");

        awaitUntil(() -> mailSender.traceIdFor("bob@example.com") != null, Duration.ofSeconds(15));
        assertThat(mailSender.traceIdFor("bob@example.com")).isEqualTo(expectedTraceId);
    }

    @Test
    void delayedOutboxPollRestoresPersistedTraceparentWithoutActiveHttpContext() {
        String delayedTraceId = "aaaabbbbccccddddeeeeffff00001111";
        String persistedTraceparent = "00-" + delayedTraceId + "-0123456789abcdef-01";

        outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .aggregateType("TASK")
                .aggregateId(UUID.randomUUID())
                .eventType("EMAIL_NOTIFICATION")
                .payload(Map.of(
                        "to", "delayed@example.com",
                        "subject", "Delayed trace",
                        "body", "Restored from outbox_events.traceparent",
                        "notificationType", "task_assigned"
                ))
                .status(OutboxStatus.PENDING)
                .attempts(0)
                .nextAttemptAt(Instant.now().minusSeconds(1))
                .requestId("req-delayed-trace")
                .traceparent(persistedTraceparent)
                .createdAt(Instant.now().minusSeconds(60))
                .build());

        int claimed = outboxRelayService.pollAndDispatch();
        assertThat(claimed).isEqualTo(1);

        awaitUntil(() -> mailSender.traceIdFor("delayed@example.com") != null, Duration.ofSeconds(15));
        assertThat(mailSender.traceIdFor("delayed@example.com")).isEqualTo(delayedTraceId);
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(j -> j.subject(userId.toString()).claim("role", "USER"));
    }

    private static void awaitUntil(BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting condition", ex);
            }
        }
        throw new AssertionError("Condition was not met within " + timeout);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TraceRecordingMailConfig {
        @Bean(name = "testMailSender")
        @Primary
        TraceRecordingMailSender testMailSender(TraceContextPropagator traceContextPropagator) {
            return new TraceRecordingMailSender(traceContextPropagator);
        }
    }

    static class TraceRecordingMailSender extends JavaMailSenderImpl {
        private final TraceContextPropagator traceContextPropagator;
        private final Map<String, String> traceIdByRecipient = new ConcurrentHashMap<>();

        TraceRecordingMailSender(TraceContextPropagator traceContextPropagator) {
            this.traceContextPropagator = traceContextPropagator;
        }

        void reset() {
            traceIdByRecipient.clear();
        }

        String traceIdFor(String email) {
            return traceIdByRecipient.get(email);
        }

        @Override
        public void send(SimpleMailMessage simpleMessage) {
            String traceId = traceContextPropagator.currentTraceId().orElse("MISSING");
            if (simpleMessage.getTo() != null) {
                for (String to : simpleMessage.getTo()) {
                    traceIdByRecipient.put(to, traceId);
                }
            }
        }

        @Override
        public void send(SimpleMailMessage... simpleMessages) {
            for (SimpleMailMessage msg : simpleMessages) {
                send(msg);
            }
        }
    }
}
