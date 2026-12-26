package com.example.demo.notifications;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.notifications.service.NotificationSseBroker;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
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

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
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
    @Autowired
    private NotificationSseBroker sseBroker;

    @BeforeEach
    void reset() {
        sseBroker.closeAll();
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, projects, users cascade");
        insertUser(ALICE, "Alice", "alice@example.com");
        insertUser(BOB, "Bob", "bob@example.com");
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Notifications', 'desc', 'IN_PROGRESS', 'MEDIUM', current_date, current_date + 10, 'NTF')""",
                PROJECT);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", PROJECT, ALICE);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, BOB);
    }

    @AfterEach
    void tearDown() {
        sseBroker.closeAll();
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
    void inboxSupportsCursorPaginationUnreadOnlyFilterAndMaxSizeClamping() throws Exception {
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

        MvcResult firstPage = mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andReturn();

        String firstId = JsonPath.read(firstPage.getResponse().getContentAsString(), "$.items[0].id");
        String cursor = JsonPath.read(firstPage.getResponse().getContentAsString(), "$.nextCursor");

        // Inserting a brand-new notification mid-scroll must NOT duplicate or shift the cursor page!
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Concurrent insert","status":"TODO","assigneeId":"%s"}"""
                                .formatted(PROJECT, BOB)))
                .andExpect(status().isCreated());

        MvcResult secondPage = mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("cursor", cursor).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist())
                .andReturn();

        String secondId = JsonPath.read(secondPage.getResponse().getContentAsString(), "$.items[0].id");
        assertThat(secondId).isNotEqualTo(firstId);

        mvc.perform(patch("/api/notifications/{id}/read", firstId).with(as(BOB)))
                .andExpect(status().isOk());

        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("unreadOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.unreadCount").value(2));

        // Oversized requests are clamped to app.pagination.notifications.max-size (50).
        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));

        // Malformed cursor returns 400 ProblemDetail.
        mvc.perform(get("/api/notifications").with(as(BOB))
                        .param("cursor", "not-a-valid-cursor"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sseStreamOpensTextEventStreamWithoutProxyBuffering() throws Exception {
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(header().string("X-Accel-Buffering", "no"));
    }

    @Test
    void sseStreamReplaysMissedNotificationsInChronologicalOrder() throws Exception {
        Instant base = Instant.parse("2026-12-26T10:00:00Z");
        UUID anchorId = insertNotification(BOB, ALICE, "Anchor notification", base, null);
        UUID missed1 = insertNotification(BOB, ALICE, "Missed first", base.plusSeconds(10), null);
        UUID missed2 = insertNotification(BOB, ALICE, "Missed second", base.plusSeconds(20), null);
        insertNotification(BOB, ALICE, "Archived missed", base.plusSeconds(30), base.plusSeconds(35));
        insertNotification(ALICE, BOB, "Other user missed", base.plusSeconds(40), null);

        MvcResult result = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", anchorId.toString()))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body)
                .contains("event:connected")
                .contains("id:" + missed1)
                .contains("Missed first")
                .contains("id:" + missed2)
                .contains("Missed second")
                .doesNotContain("Anchor notification")
                .doesNotContain("Archived missed")
                .doesNotContain("Other user missed")
                .doesNotContain("event:resync");
        assertThat(body.indexOf("Missed first")).isLessThan(body.indexOf("Missed second"));
    }

    @Test
    void sseStreamEmitsResyncForInvalidUnknownArchivedOrOtherUsersLastEventId() throws Exception {
        Instant base = Instant.parse("2026-12-26T10:00:00Z");
        UUID archivedId = insertNotification(BOB, ALICE, "Archived anchor", base, base.plusSeconds(5));
        UUID aliceNotifId = insertNotification(ALICE, BOB, "Alice anchor", base, null);

        String invalidBody = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", "not-a-uuid"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(invalidBody).contains("event:resync").contains("invalid_last_event_id");

        String unknownBody = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(unknownBody).contains("event:resync").contains("unknown_last_event_id");

        String archivedBody = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", archivedId.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(archivedBody).contains("event:resync").contains("unknown_last_event_id");

        String otherUserBody = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", aliceNotifId.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(otherUserBody).contains("event:resync").contains("unknown_last_event_id");
    }

    @Test
    void sseStreamEmitsResyncWhenMoreThanFiftyNotificationsWereMissed() throws Exception {
        Instant base = Instant.parse("2026-12-26T10:00:00Z");
        UUID anchorId = insertNotification(BOB, ALICE, "Anchor", base, null);
        for (int i = 1; i <= 51; i++) {
            insertNotification(BOB, ALICE, "Burst " + i, base.plusSeconds(i), null);
        }

        String body = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("Last-Event-ID", anchorId.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .contains("event:resync")
                .contains("too_many_missed")
                .doesNotContain("Burst 1");
    }

    @Test
    void sseStreamCapsConnectionsAtThreePerUserAndReplacesOldest() throws Exception {
        MvcResult first = mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());
        assertThat(sseBroker.activeConnectionCount(BOB)).isEqualTo(3);

        // Opening a 4th stream evicts the 1st stream with an explicit "replaced" event.
        mvc.perform(get("/api/notifications/stream").with(as(BOB))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());

        assertThat(sseBroker.activeConnectionCount(BOB)).isEqualTo(3);
        assertThat(first.getResponse().getContentAsString())
                .contains("event:replaced")
                .contains("max_connections_exceeded");
    }

    private UUID insertNotification(UUID recipientId, UUID actorId, String title, Instant createdAt, Instant archivedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into notifications (id, recipient_id, actor_id, project_id, type, title, body, created_at, archived_at)
                values (?, ?, ?, ?, 'TASK_ASSIGNED', ?, 'body', ?, ?)""",
                id,
                recipientId,
                actorId,
                PROJECT,
                title,
                Timestamp.from(createdAt),
                archivedAt != null ? Timestamp.from(archivedAt) : null);
        return id;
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
