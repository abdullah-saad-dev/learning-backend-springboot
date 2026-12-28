package com.example.demo.auth;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.storage.infrastructure.s3.S3StorageProperties;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class AvatarApiIntegrationTest {

    private static final UUID ALICE = UUID.fromString("01f11900-0000-7000-8000-00000000a11c");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private S3Client s3Client;
    @Autowired
    private S3StorageProperties storageProperties;
    @Autowired
    @Qualifier("avatarStorageCircuitBreaker")
    private CircuitBreaker avatarStorageCircuitBreaker;

    @BeforeEach
    void setUp() {
        avatarStorageCircuitBreaker.reset();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, 'Alice', 'alice@example.com', 'x', 'USER', true)""", ALICE);
    }

    @AfterEach
    void tearDown() {
        avatarStorageCircuitBreaker.reset();
    }

    @Test
    void uploadReplaceAndDeleteAvatarEndToEndWithMinio() throws Exception {
        byte[] firstPng = createPng(400, 300, Color.BLUE);
        MvcResult firstUpload = mvc.perform(multipart("/auth/me/avatar")
                        .file(new MockMultipartFile("file", "first.png", "image/png", firstPng))
                        .with(as(ALICE)))
                .andExpect(status().isOk())
                .andReturn();

        String firstUrl = JsonPath.read(firstUpload.getResponse().getContentAsString(), "$.avatarUrl");
        assertThat(firstUrl).startsWith("/avatars/" + ALICE + "/").endsWith(".jpg");
        String firstKey = "avatars/" + firstUrl.substring("/avatars/".length());

        // Object exists in MinIO as sanitized immutable JPEG
        HeadObjectResponse head = s3Client.headObject(HeadObjectRequest.builder()
                .bucket(storageProperties.bucket())
                .key(firstKey)
                .build());
        assertThat(head.contentType()).isEqualTo("image/jpeg");
        assertThat(head.cacheControl()).contains("immutable");

        // Public-read bucket policy allows anonymous GET directly from MinIO
        String directUrl = storageProperties.endpoint() + "/" + storageProperties.bucket() + "/" + firstKey;
        HttpResponse<byte[]> directResponse = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(directUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()
        );
        assertThat(directResponse.statusCode()).isEqualTo(200);
        BufferedImage fetched = ImageIO.read(new ByteArrayInputStream(directResponse.body()));
        assertThat(fetched.getWidth()).isEqualTo(256);
        assertThat(fetched.getHeight()).isEqualTo(256);

        // Updating username/bio via PUT /auth/me preserves avatarUrl
        mvc.perform(put("/auth/me").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"Alice Renamed","bio":"Platform engineer"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("Alice Renamed"))
                .andExpect(jsonPath("$.avatarUrl").value(firstUrl));

        // Replacing avatar generates a fresh UUID URL and deletes the previous object
        byte[] secondPng = createPng(300, 400, Color.GREEN);
        MvcResult secondUpload = mvc.perform(multipart("/auth/me/avatar")
                        .file(new MockMultipartFile("file", "second.png", "image/png", secondPng))
                        .with(as(ALICE)))
                .andExpect(status().isOk())
                .andReturn();

        String secondUrl = JsonPath.read(secondUpload.getResponse().getContentAsString(), "$.avatarUrl");
        assertThat(secondUrl).isNotEqualTo(firstUrl).startsWith("/avatars/" + ALICE + "/").endsWith(".jpg");
        String secondKey = "avatars/" + secondUrl.substring("/avatars/".length());

        assertThatThrownBy(() -> s3Client.headObject(HeadObjectRequest.builder()
                .bucket(storageProperties.bucket())
                .key(firstKey)
                .build()))
                .isInstanceOf(NoSuchKeyException.class);

        // Deleting avatar clears DB column and removes object from MinIO
        mvc.perform(delete("/auth/me/avatar").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").doesNotExist());

        assertThatThrownBy(() -> s3Client.headObject(HeadObjectRequest.builder()
                .bucket(storageProperties.bucket())
                .key(secondKey)
                .build()))
                .isInstanceOf(NoSuchKeyException.class);
    }

    @Test
    void rejectsSpoofedNonImageFileWith400ProblemDetail() throws Exception {
        MockMultipartFile spoofed = new MockMultipartFile(
                "file", "avatar.jpg", "image/jpeg", "not a real image".getBytes(StandardCharsets.UTF_8)
        );
        mvc.perform(multipart("/auth/me/avatar").file(spoofed).with(as(ALICE)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid avatar image"));
    }

    @Test
    void returns503WhenStorageCircuitIsOpenWhileProfileTextStillWorks() throws Exception {
        avatarStorageCircuitBreaker.transitionToOpenState();
        MockMultipartFile validPng = new MockMultipartFile(
                "file", "pic.png", "image/png", createPng(100, 100, Color.RED)
        );

        mvc.perform(multipart("/auth/me/avatar").file(validPng).with(as(ALICE)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.title").value("Storage unavailable"));

        mvc.perform(put("/auth/me").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"Alice Still Works","bio":"Outage resilient"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("Alice Still Works"));
    }

    private static byte[] createPng(int width, int height, Color color) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(builder -> builder.subject(userId.toString()));
    }
}
