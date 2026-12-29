package com.example.demo.auth;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.notifications.service.NotificationSseBroker;
import com.example.demo.storage.port.AvatarStorage;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class AccountDeletionIntegrationTest {

    private static final String EMAIL = "leaving@example.com";
    private static final String CO_MANAGER_EMAIL = "comanager@example.com";
    private static final String PASSWORD = "correct-horse-battery-staple-1!";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AvatarStorage avatarStorage;
    @Autowired
    private NotificationSseBroker sseBroker;
    @Autowired
    private org.springframework.core.env.Environment environment;

    private UUID leavingId;
    private UUID coManagerId;

    @BeforeEach
    void setUp() {
        sseBroker.closeAll();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        leavingId = users.save(User.builder()
                .username("leaving")
                .email(EMAIL)
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build()).getId();
        coManagerId = users.save(User.builder()
                .username("comanager")
                .email(CO_MANAGER_EMAIL)
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build()).getId();
    }

    @AfterEach
    void tearDown() {
        sseBroker.closeAll();
    }

    @Test
    void wrongPasswordReturns400AndKeepsAccountIntact() throws Exception {
        String token = login(EMAIL);

        mvc.perform(delete("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"wrong-password\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Invalid password"));

        assertThat(users.findById(leavingId)).isPresent();
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void soleManagerOfSharedProjectIsBlockedWith409AndRollsBack() throws Exception {
        String token = login(EMAIL);
        UUID sharedProject = UUID.randomUUID();
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Team Core', 'desc', 'IN_PROGRESS', 'MEDIUM', current_date, current_date + 7, 'CORE')""",
                sharedProject);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", sharedProject, leavingId);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", sharedProject, coManagerId);

        mvc.perform(delete("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Cannot delete account"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Team Core")));

        assertThat(users.findById(leavingId)).isPresent();
        assertThat(jdbc.queryForObject("select count(*) from projects where id = ?", Integer.class, sharedProject))
                .isEqualTo(1);
    }

    @Test
    void deleteAccountCleansUpProjectsAvatarSseRevokesJwtAndFreesEmail() throws Exception {
        String token = login(EMAIL);

        // Upload a real avatar to MinIO Testcontainer
        byte[] pngBytes = createSamplePng();
        MvcResult uploadResult = mvc.perform(multipart("/auth/me/avatar")
                        .file(new MockMultipartFile("file", "pic.png", "image/png", pngBytes))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String avatarUrl = JsonPath.read(uploadResult.getResponse().getContentAsString(), "$.avatarUrl");
        String objectKey = avatarStorage.extractManagedKey(avatarUrl).orElseThrow();

        // Confirm object exists in MinIO before account deletion
        String minioEndpoint = environment.getProperty("app.storage.s3.endpoint");
        String bucket = environment.getProperty("app.storage.s3.bucket");
        HttpClient httpClient = HttpClient.newHttpClient();
        HttpResponse<Void> beforeDelete = httpClient.send(
                HttpRequest.newBuilder(URI.create(minioEndpoint + "/" + bucket + "/" + objectKey))
                        .method("HEAD", HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(beforeDelete.statusCode()).isEqualTo(200);

        // Seed 1 solo project (must be auto-deleted)
        UUID soloProject = UUID.randomUUID();
        UUID soloTask = UUID.randomUUID();
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Personal Notes', 'solo', 'PLANNED', 'LOW', current_date, current_date + 7, 'SOLO')""",
                soloProject);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", soloProject, leavingId);
        jdbc.update("""
                insert into tasks (id, project_id, title, status, priority, task_number, assignee_id)
                values (?, ?, 'Solo task', 'TODO', 'LOW', 1, ?)""",
                soloTask, soloProject, leavingId);

        // Seed 1 shared project with a co-manager (must remain; assignee & comment author nullified)
        UUID sharedProject = UUID.randomUUID();
        UUID sharedTask = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Shared App', 'team', 'IN_PROGRESS', 'HIGH', current_date, current_date + 7, 'APP')""",
                sharedProject);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", sharedProject, leavingId);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", sharedProject, coManagerId);
        jdbc.update("""
                insert into tasks (id, project_id, title, status, priority, task_number, assignee_id)
                values (?, ?, 'Shared task', 'TODO', 'HIGH', 1, ?)""",
                sharedTask, sharedProject, leavingId);
        jdbc.update("""
                insert into task_comments (id, task_id, author_id, body)
                values (?, ?, ?, 'Important context')""",
                commentId, sharedTask, leavingId);

        // Open an SSE stream for the leaving user
        sseBroker.subscribe(leavingId);
        assertThat(sseBroker.activeConnectionCount(leavingId)).isEqualTo(1);

        // Delete account
        mvc.perform(delete("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));

        // User row and solo project are gone
        assertThat(users.findById(leavingId)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from projects where id = ?", Integer.class, soloProject))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from tasks where id = ?", Integer.class, soloTask))
                .isZero();

        // Shared project survives with assignee & comment author nullified
        assertThat(jdbc.queryForObject("select count(*) from projects where id = ?", Integer.class, sharedProject))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select assignee_id from tasks where id = ?", UUID.class, sharedTask))
                .isNull();
        assertThat(jdbc.queryForObject("select author_id from task_comments where id = ?", UUID.class, commentId))
                .isNull();

        // Audit record kept
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_logs where action = 'USER_DELETED' and entity_id = ?",
                Integer.class, leavingId)).isEqualTo(1);

        // SSE stream closed
        assertThat(sseBroker.activeConnectionCount(leavingId)).isZero();

        // Avatar removed asynchronously from MinIO via Outbox -> Kafka
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(15).toNanos();
        int afterStatus = 200;
        while (System.nanoTime() < deadline) {
            HttpResponse<Void> afterDelete = httpClient.send(
                    HttpRequest.newBuilder(URI.create(minioEndpoint + "/" + bucket + "/" + objectKey))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            afterStatus = afterDelete.statusCode();
            if (afterStatus == 404) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(afterStatus).isEqualTo(404);

        // Previous JWT is immediately revoked in Redis
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized());

        // Email can be registered again
        mvc.perform(post("/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"reborn","email":"%s","password":"%s"}"""
                                .formatted(EMAIL, PASSWORD)))
                .andExpect(status().isOk());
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
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
