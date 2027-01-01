package com.example.demo.cache;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.project.CachedProjectRole;
import com.example.demo.project.ProjectSecurity;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class ReadCacheIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery-staple-1!";
    private static final UUID ALICE = UUID.fromString("01f11900-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11900-0000-7000-8000-00000000b0b0");
    private static final UUID CHARLIE = UUID.fromString("01f11900-0000-7000-8000-00000000c0c0");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private TransactionAwareCacheEvictor cacheEvictor;
    @Autowired
    private ProjectSecurity projectSecurity;
    @Autowired
    @Qualifier("readCacheCircuitBreaker")
    private CircuitBreaker readCacheCircuitBreaker;

    @BeforeEach
    void setUp() {
        readCacheCircuitBreaker.reset();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        String hash = passwordEncoder.encode(PASSWORD);
        insertUser(ALICE, "alice", "alice@example.com", hash);
        insertUser(BOB, "bob", "bob@example.com", hash);
        insertUser(CHARLIE, "charlie", "charlie@example.com", hash);
    }

    @Test
    void getMeCachesProfileInRedisWithTtlAndEvictsAfterProfileUpdateAndAvatarChange() throws Exception {
        String key = "managable:cache:user-profile:" + ALICE;
        double hitsBefore = requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_HIT);
        double missesBefore = requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_MISS);

        // First call: miss -> populates Redis with TTL
        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));

        assertThat(redisTemplate.hasKey(key)).isTrue();
        Long ttlSeconds = redisTemplate.getExpire(key, TimeUnit.SECONDS);
        assertThat(ttlSeconds).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(600L);
        assertThat(requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_MISS)).isEqualTo(missesBefore + 1.0);

        // Second call: hit
        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));

        assertThat(requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_HIT)).isEqualTo(hitsBefore + 1.0);

        // Profile update evicts after commit
        mvc.perform(put("/auth/me").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"alice-updated","bio":"new bio"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice-updated"));

        assertThat(redisTemplate.hasKey(key)).isFalse();

        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice-updated"))
                .andExpect(jsonPath("$.bio").value("new bio"));
        assertThat(redisTemplate.hasKey(key)).isTrue();

        // Avatar upload evicts profile cache
        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", createSamplePng());
        mvc.perform(multipart("/auth/me/avatar").file(file).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").isNotEmpty());

        assertThat(redisTemplate.hasKey(key)).isFalse();

        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").isNotEmpty());
        assertThat(redisTemplate.hasKey(key)).isTrue();

        // Avatar delete evicts profile cache
        mvc.perform(delete("/auth/me/avatar").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").doesNotExist());

        assertThat(redisTemplate.hasKey(key)).isFalse();
    }

    @Test
    void rolledBackTransactionDoesNotEvictCachedProfile() throws Exception {
        String key = "managable:cache:user-profile:" + ALICE;
        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk());
        assertThat(redisTemplate.hasKey(key)).isTrue();

        transactionTemplate.executeWithoutResult(status -> {
            cacheEvictor.evictAfterCommit(CacheNamespaces.USER_PROFILE, ALICE.toString());
            status.setRollbackOnly();
        });

        assertThat(redisTemplate.hasKey(key)).isTrue();
    }

    @Test
    void projectRoleCachesInSingleKeyPreserves404AndEvictsOnMembershipAndDeletionMutations() throws Exception {
        String projectBody = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Cache Test","priority":"MEDIUM","status":"IN_PROGRESS"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(JsonPath.read(projectBody, "$.id"));

        String aliceRoleKey = "managable:cache:project-role:" + projectId + ":" + ALICE;
        String bobRoleKey = "managable:cache:project-role:" + projectId + ":" + BOB;

        // Non-member lookup caches NONE and returns 404
        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(BOB)))
                .andExpect(status().isNotFound());
        assertThat(redisTemplate.opsForValue().get(bobRoleKey)).contains("NONE");

        // Adding Bob evicts NONE so he immediately gains access
        mvc.perform(post("/api/projects/" + projectId + "/members").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());
        assertThat(redisTemplate.hasKey(bobRoleKey)).isFalse();

        assertThat(projectSecurity.resolveRole(projectId, BOB)).isEqualTo(CachedProjectRole.MEMBER);
        assertThat(redisTemplate.opsForValue().get(bobRoleKey)).contains("MEMBER");
        assertThat(projectSecurity.resolveRole(projectId, ALICE)).isEqualTo(CachedProjectRole.MANAGER);
        assertThat(redisTemplate.opsForValue().get(aliceRoleKey)).contains("MANAGER");

        // Promote Bob -> evicts role cache
        mvc.perform(put("/api/projects/" + projectId + "/members/" + BOB + "/role").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"role":"MANAGER"}"""))
                .andExpect(status().isOk());
        assertThat(redisTemplate.hasKey(bobRoleKey)).isFalse();
        assertThat(projectSecurity.resolveRole(projectId, BOB)).isEqualTo(CachedProjectRole.MANAGER);

        // Remove Bob -> evicts role cache; Bob immediately gets 404
        mvc.perform(delete("/api/projects/" + projectId + "/members/" + BOB).with(as(ALICE)))
                .andExpect(status().isNoContent());
        assertThat(redisTemplate.hasKey(bobRoleKey)).isFalse();
        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(BOB)))
                .andExpect(status().isNotFound());

        // Populate Alice & Bob keys, then fetch latest version and delete project -> evicts all member role keys
        assertThat(projectSecurity.resolveRole(projectId, ALICE)).isEqualTo(CachedProjectRole.MANAGER);
        assertThat(redisTemplate.hasKey(aliceRoleKey)).isTrue();
        String latestProjectBody = mvc.perform(get("/api/projects/" + projectId).with(as(ALICE)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long latestVersion = ((Number) JsonPath.read(latestProjectBody, "$.version")).longValue();
        mvc.perform(delete("/api/projects/" + projectId).with(as(ALICE))
                        .param("version", String.valueOf(latestVersion)))
                .andExpect(status().isNoContent());
        assertThat(redisTemplate.hasKey(aliceRoleKey)).isFalse();
    }

    @Test
    void projectMembersListCachesWithTenantIsolationAndEvictsOnMemberRenameAndAccountDeletion() throws Exception {
        String projectBody = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Team Cache","priority":"HIGH","status":"IN_PROGRESS"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(JsonPath.read(projectBody, "$.id"));
        String membersKey = "managable:cache:project-members:" + projectId;

        mvc.perform(post("/api/projects/" + projectId + "/members").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());

        double hitsBefore = requestCount(CacheNamespaces.PROJECT_MEMBERS, ReadCacheMetrics.OUTCOME_HIT);

        // Warm cache
        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(redisTemplate.hasKey(membersKey)).isTrue();
        Long ttlSeconds = redisTemplate.getExpire(membersKey, TimeUnit.SECONDS);
        assertThat(ttlSeconds).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(Duration.ofMinutes(5).toSeconds());

        // Second member call is a hit
        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(requestCount(CacheNamespaces.PROJECT_MEMBERS, ReadCacheMetrics.OUTCOME_HIT)).isEqualTo(hitsBefore + 1.0);

        // Outsider still gets 404 even when list is warm in Redis
        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(CHARLIE)))
                .andExpect(status().isNotFound());

        // Bob renames himself -> UserProfileUpdatedEvent evicts project-members after commit
        mvc.perform(put("/auth/me").with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"bobby-new","bio":"renamed"}"""))
                .andExpect(status().isOk());
        assertThat(redisTemplate.hasKey(membersKey)).isFalse();

        String afterRename = mvc.perform(get("/api/projects/" + projectId + "/members").with(as(ALICE)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(afterRename).contains("bobby-new").doesNotContain("\"username\":\"bob\"");
        assertThat(redisTemplate.hasKey(membersKey)).isTrue();

        // Bob deletes his account -> evicts role and project-members caches
        String bobRoleKey = "managable:cache:project-role:" + projectId + ":" + BOB;
        assertThat(projectSecurity.resolveRole(projectId, BOB)).isEqualTo(CachedProjectRole.MEMBER);
        assertThat(redisTemplate.hasKey(bobRoleKey)).isTrue();

        mvc.perform(delete("/auth/me").with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"password":"%s"}""".formatted(PASSWORD)))
                .andExpect(status().isNoContent());

        assertThat(redisTemplate.hasKey(bobRoleKey)).isFalse();
        assertThat(redisTemplate.hasKey(membersKey)).isFalse();

        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void openCircuitBreakerFailsOpenToPostgresWithoutBreakingReads() throws Exception {
        String projectBody = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Fallback","priority":"LOW","status":"PLANNED"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(JsonPath.read(projectBody, "$.id"));

        double profileErrorsBefore = requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_ERROR);
        double memberErrorsBefore = requestCount(CacheNamespaces.PROJECT_MEMBERS, ReadCacheMetrics.OUTCOME_ERROR);

        readCacheCircuitBreaker.transitionToOpenState();

        mvc.perform(get("/auth/me").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));

        mvc.perform(get("/api/projects/" + projectId + "/members").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        assertThat(requestCount(CacheNamespaces.USER_PROFILE, ReadCacheMetrics.OUTCOME_ERROR))
                .isGreaterThan(profileErrorsBefore);
        assertThat(requestCount(CacheNamespaces.PROJECT_MEMBERS, ReadCacheMetrics.OUTCOME_ERROR))
                .isGreaterThan(memberErrorsBefore);
    }

    private double requestCount(String namespace, String outcome) {
        return meterRegistry.get("cache.requests")
                .tag("cache", namespace)
                .tag("outcome", outcome)
                .counter()
                .count();
    }

    private void insertUser(UUID id, String username, String email, String passwordHash) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, ?, 'USER', true)""", id, username, email, passwordHash);
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(j -> j.subject(userId.toString()).claim("role", "USER"));
    }

    private static byte[] createSamplePng() throws Exception {
        BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 32, 32);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
