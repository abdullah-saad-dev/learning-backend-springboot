package com.example.demo.auth;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.otp.port.OtpRecord;
import com.example.demo.auth.otp.port.OtpStore;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.outbox.OutboxEvent;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.outbox.ProcessedOutboxEventRepository;
import com.example.demo.outbox.port.OutboxMessage;
import com.example.demo.outbox.port.OutboxMessagePublisher;
import com.example.demo.outbox.port.UserDeletedMessage;
import com.example.demo.storage.port.AvatarStorage;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.outbox.kafka.retry.attempts=3",
        "app.outbox.kafka.retry.initial-delay-ms=100",
        "app.outbox.kafka.retry.multiplier=1.0",
        "app.outbox.kafka.retry.max-delay-ms=200"
})
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class AccountDeletionKafkaIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery-staple-1!";
    private static final String EMAIL = "kafka-delete@example.com";

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private ProcessedOutboxEventRepository processedOutboxEventRepository;
    @Autowired
    private OutboxMessagePublisher messagePublisher;
    @Autowired
    private AvatarStorage avatarStorage;
    @Autowired
    private OtpStore otpStore;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Environment environment;
    @Autowired
    @Qualifier("avatarStorageCircuitBreaker")
    private CircuitBreaker avatarStorageCircuitBreaker;
    @Autowired
    @Qualifier("outboxKafkaCircuitBreaker")
    private CircuitBreaker outboxKafkaCircuitBreaker;
    @Autowired
    @Qualifier("otpRedisCircuitBreaker")
    private CircuitBreaker otpRedisCircuitBreaker;

    @BeforeEach
    void setUp() {
        avatarStorageCircuitBreaker.reset();
        outboxKafkaCircuitBreaker.reset();
        otpRedisCircuitBreaker.reset();
        otpStore.deleteByEmail(EMAIL);
        otpStore.deleteByEmail("dedupe-del@example.com");
        otpStore.deleteByEmail("s3outage@example.com");
        jdbc.execute("truncate table processed_outbox_events, outbox_events, audit_logs, tasks, projects, users cascade");
    }

    @AfterEach
    void tearDown() {
        avatarStorageCircuitBreaker.reset();
        outboxKafkaCircuitBreaker.reset();
        otpRedisCircuitBreaker.reset();
        otpStore.deleteByEmail(EMAIL);
        otpStore.deleteByEmail("dedupe-del@example.com");
        otpStore.deleteByEmail("s3outage@example.com");
    }

    @Test
    void deleteAccountEnqueuesOutboxAndCleansUpAvatarAndOtpViaKafka() throws Exception {
        User user = users.saveAndFlush(User.builder()
                .username("kafkadel")
                .email(EMAIL)
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build());
        String token = login(EMAIL);

        // Upload a real avatar to MinIO
        MvcResult upload = mvc.perform(multipart("/auth/me/avatar")
                        .file(new MockMultipartFile("file", "pic.png", "image/png", createSamplePng()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String avatarUrl = JsonPath.read(upload.getResponse().getContentAsString(), "$.avatarUrl");
        String objectKey = avatarStorage.extractManagedKey(avatarUrl).orElseThrow();
        assertThat(headAvatarStatus(objectKey)).isEqualTo(200);

        // Plant a pending OTP for the same email in Redis
        otpStore.save(EMAIL, new OtpRecord("a".repeat(64), Instant.now().plusSeconds(300), false, 0, Instant.now()),
                Duration.ofMinutes(5));
        assertThat(otpStore.findByEmail(EMAIL)).isPresent();

        double processedBefore = meterRegistry.get("auth.account.deleted.processed").counter().count();

        mvc.perform(delete("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isNoContent());

        // Outbox row exists and transitions to SENT
        List<OutboxEvent> rows = outboxEventRepository.findAll().stream()
                .filter(e -> OutboxMessage.EVENT_USER_DELETED.equals(e.getEventType())
                        && user.getId().equals(e.getAggregateId()))
                .toList();
        assertThat(rows).hasSize(1);
        UUID eventId = rows.getFirst().getId();

        awaitUntil(() -> outboxEventRepository.findById(eventId)
                .map(e -> e.getStatus() == OutboxStatus.SENT)
                .orElse(false), Duration.ofSeconds(15));
        awaitUntil(() -> processedOutboxEventRepository.existsById(eventId), Duration.ofSeconds(15));
        awaitUntil(() -> headAvatarStatus(objectKey) == 404, Duration.ofSeconds(15));

        assertThat(otpStore.findByEmail(EMAIL)).isEmpty();
        assertThat(meterRegistry.get("auth.account.deleted.processed").counter().count())
                .isGreaterThanOrEqualTo(processedBefore + 1.0);
    }

    @Test
    void duplicateUserDeletedMessageIsSkippedIdempotently() {
        UUID eventId = UUID.randomUUID();
        UserDeletedMessage msg = new UserDeletedMessage(
                eventId, UUID.randomUUID(), "dedupe-del@example.com", null, "req-dup-del");
        double processedBefore = meterRegistry.get("auth.account.deleted.processed").counter().count();
        double dedupBefore = meterRegistry.get("auth.account.deleted.deduplicated").counter().count();

        messagePublisher.publish(msg.toOutboxMessage());
        awaitUntil(() -> processedOutboxEventRepository.existsById(eventId), Duration.ofSeconds(15));
        awaitUntil(() -> meterRegistry.get("auth.account.deleted.processed").counter().count() >= processedBefore + 1.0,
                Duration.ofSeconds(10));

        messagePublisher.publish(msg.toOutboxMessage());
        awaitUntil(() -> meterRegistry.get("auth.account.deleted.deduplicated").counter().count() >= dedupBefore + 1.0,
                Duration.ofSeconds(15));
    }

    @Test
    void s3OutageRetriesNonBlockinglyRoutesToDltAndRecoversOnRetryEvent() throws Exception {
        User user = users.saveAndFlush(User.builder()
                .username("s3outage")
                .email("s3outage@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build());
        String token = login("s3outage@example.com");

        MvcResult upload = mvc.perform(multipart("/auth/me/avatar")
                        .file(new MockMultipartFile("file", "pic.png", "image/png", createSamplePng()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String avatarUrl = JsonPath.read(upload.getResponse().getContentAsString(), "$.avatarUrl");
        String objectKey = avatarStorage.extractManagedKey(avatarUrl).orElseThrow();
        assertThat(headAvatarStatus(objectKey)).isEqualTo(200);

        double retriesBefore = meterRegistry.get("auth.account.deleted.retries").counter().count();
        double failuresBefore = meterRegistry.get("auth.account.deleted.failures").counter().count();
        double dltBefore = meterRegistry.get("outbox.kafka.dlt").counter().count();

        // Simulate S3 outage -> delete throws -> Kafka retries non-blockingly -> DLT
        avatarStorageCircuitBreaker.transitionToOpenState();
        UUID failedEventId = UUID.randomUUID();
        messagePublisher.publish(new UserDeletedMessage(
                failedEventId, user.getId(), "s3outage@example.com", avatarUrl, "req-s3-outage"
        ).toOutboxMessage());

        awaitUntil(() -> meterRegistry.get("auth.account.deleted.failures").counter().count() >= failuresBefore + 1.0,
                Duration.ofSeconds(20));

        assertThat(meterRegistry.get("auth.account.deleted.retries").counter().count()).isGreaterThan(retriesBefore);
        assertThat(meterRegistry.get("outbox.kafka.dlt").counter().count()).isGreaterThanOrEqualTo(dltBefore + 1.0);
        assertThat(processedOutboxEventRepository.existsById(failedEventId)).isFalse();
        assertThat(headAvatarStatus(objectKey)).isEqualTo(200);

        // Once S3 recovers, replaying with a new event clears the avatar cleanly
        avatarStorageCircuitBreaker.reset();
        UUID replayEventId = UUID.randomUUID();
        messagePublisher.publish(new UserDeletedMessage(
                replayEventId, user.getId(), "s3outage@example.com", avatarUrl, "req-s3-recovered"
        ).toOutboxMessage());

        awaitUntil(() -> processedOutboxEventRepository.existsById(replayEventId), Duration.ofSeconds(15));
        awaitUntil(() -> headAvatarStatus(objectKey) == 404, Duration.ofSeconds(15));
    }

    private int headAvatarStatus(String objectKey) {
        try {
            String minioEndpoint = environment.getProperty("app.storage.s3.endpoint");
            String bucket = environment.getProperty("app.storage.s3.bucket");
            HttpResponse<Void> res = httpClient.send(
                    HttpRequest.newBuilder(URI.create(minioEndpoint + "/" + bucket + "/" + objectKey))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            return res.statusCode();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to HEAD avatar object", ex);
        }
    }

    private String login(String email) throws Exception {
        MvcResult result = mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}""".formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    private static byte[] createSamplePng() throws Exception {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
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
}
