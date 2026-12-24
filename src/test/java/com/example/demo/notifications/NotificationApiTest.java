package com.example.demo.notifications;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class NotificationApiTest {

    private static final UUID ALICE = UUID.fromString("01f11400-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11400-0000-7000-8000-00000000b0b0");
    private static final UUID PROJECT = UUID.fromString("01f11400-0000-7000-8000-00000000a11d");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.execute("truncate table notifications, task_comments, audit_logs, projects, users cascade");
        insertUser(ALICE, "Alice", "alice@example.com");
        insertUser(BOB, "Bob", "bob@example.com");
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Notifications', 'desc', 'IN_PROGRESS', 'MEDIUM', current_date, current_date + 10, 'NTF')""",
                PROJECT);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", PROJECT, ALICE);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, BOB);
    }

    @Test
    void assignmentAndPromotionCreateNotificationsWithReadUnreadMarkAllArchiveAnd404Isolation() throws Exception {
        // Assign Bob to a task -> TASK_ASSIGNED
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Check inbox","status":"TODO","assigneeId":"%s"}"""
                                .formatted(PROJECT, BOB)))
                .andExpect(status().isCreated());

        // Promote Bob to Manager -> PROJECT_MANAGER_PROMOTED
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/projects/{id}/members/{userId}/role", PROJECT, BOB).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"role":"MANAGER"}"""))
                .andExpect(status().isOk());

        MvcResult inboxRes = mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andReturn();

        String firstId = JsonPath.read(inboxRes.getResponse().getContentAsString(), "$.items[0].id");

        // Alice cannot read/unread/archive Bob's notification -> 404
        mvc.perform(patch("/api/notifications/{id}/read", firstId).with(as(ALICE)))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/notifications/{id}/unread", firstId).with(as(ALICE)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/notifications/{id}", firstId).with(as(ALICE)))
                .andExpect(status().isNotFound());

        // Mark one read, then unread
        mvc.perform(patch("/api/notifications/{id}/read", firstId).with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true));
        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(jsonPath("$.unreadCount").value(1));

        mvc.perform(patch("/api/notifications/{id}/unread", firstId).with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(false));
        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(jsonPath("$.unreadCount").value(2));

        // Mark all read
        mvc.perform(post("/api/notifications/read-all").with(as(BOB)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(jsonPath("$.unreadCount").value(0));

        // Archive removes it from inbox
        mvc.perform(delete("/api/notifications/{id}", firstId).with(as(BOB)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void inboxSupportsPaginationUnreadOnlyFilterAndMaxSizeClamping() throws Exception {
        // Assign Bob to a task -> TASK_ASSIGNED
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Paginate inbox","status":"TODO","assigneeId":"%s"}"""
                                .formatted(PROJECT, BOB)))
                .andExpect(status().isCreated());

        // Promote Bob to Manager -> PROJECT_MANAGER_PROMOTED
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/projects/{id}/members/{userId}/role", PROJECT, BOB).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"role":"MANAGER"}"""))
                .andExpect(status().isOk());

        MvcResult page0 = mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andReturn();

        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.hasMore").value(false));

        String firstId = JsonPath.read(page0.getResponse().getContentAsString(), "$.items[0].id");
        mvc.perform(patch("/api/notifications/{id}/read", firstId).with(as(BOB)))
                .andExpect(status().isOk());

        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("unreadOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.unreadCount").value(1));

        // Oversized requests are clamped to app.pagination.notifications.max-size (50).
        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));
    }

    @Test
    void sseStreamOpensTextEventStreamWithoutProxyBuffering() throws Exception {
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(header().string("X-Accel-Buffering", "no"));
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(builder -> builder.subject(userId.toString()));
    }

    private void insertUser(UUID id, String username, String email) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', 'USER', true)""", id, username, email);
    }
}
