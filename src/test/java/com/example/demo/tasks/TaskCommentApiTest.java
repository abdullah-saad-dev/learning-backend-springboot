package com.example.demo.tasks;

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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class TaskCommentApiTest {

    private static final UUID ALICE = UUID.fromString("01f11400-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11400-0000-7000-8000-00000000b0b0");
    private static final UUID CHARLIE = UUID.fromString("01f11400-0000-7000-8000-00000000c0c0");
    private static final UUID OUTSIDER = UUID.fromString("01f11400-0000-7000-8000-00000000d0d0");
    private static final UUID ADMIN = UUID.fromString("01f11400-0000-7000-8000-00000000ad01");
    private static final UUID PROJECT = UUID.fromString("01f11400-0000-7000-8000-00000000a11d");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    private String taskId;

    @BeforeEach
    void reset() throws Exception {
        jdbc.execute("truncate table notifications, task_comments, audit_logs, projects, users cascade");
        insertUser(ALICE, "Alice Smith", "alice@example.com");
        insertUser(BOB, "Bob Jones", "bob@example.com");
        insertUser(CHARLIE, "Charlie Day", "charlie@example.com");
        insertUser(OUTSIDER, "Eve Outsider", "eve@example.com");

        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Core API', 'desc', 'IN_PROGRESS', 'HIGH', current_date, current_date + 10, 'CORE')""",
                PROJECT);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", PROJECT, ALICE);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, BOB);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, CHARLIE);

        MvcResult created = mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Add comments","status":"IN_PROGRESS","assigneeId":"%s"}"""
                                .formatted(PROJECT, BOB)))
                .andExpect(status().isCreated())
                .andReturn();
        taskId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        // Clear the initial TASK_ASSIGNED notification so comment notification assertions stay isolated.
        jdbc.execute("delete from notifications");
    }

    @Test
    void membersCanCreateAndListCommentsAndNonMembersReceive404() throws Exception {
        MvcResult result = mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"First comment"}"""))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.body").value("First comment"))
                .andExpect(jsonPath("$.authorUsername").value("Bob Jones"))
                .andReturn();

        String commentId = JsonPath.read(result.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(commentId))
                .andExpect(jsonPath("$.hasMore").value(false));

        // Outsider receives 404 on every verb (no cross-tenant existence leak).
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(OUTSIDER)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(OUTSIDER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"intrude"}"""))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(OUTSIDER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"tamper"}"""))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(OUTSIDER)))
                .andExpect(status().isNotFound());
    }

    @Test
    void authorEditsAndAuthorOrManagerDeletesWith403ForUnauthorizedMembers() throws Exception {
        MvcResult result = mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Original"}"""))
                .andExpect(status().isCreated())
                .andReturn();
        String commentId = JsonPath.read(result.getResponse().getContentAsString(), "$.id");

        // Charlie (non-author member) cannot edit or delete Bob's comment.
        mvc.perform(put("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(CHARLIE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Hijack"}"""))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(CHARLIE)))
                .andExpect(status().isForbidden());

        // Alice (project manager) cannot edit Bob's comment, but can delete it.
        mvc.perform(put("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Manager edit"}"""))
                .andExpect(status().isForbidden());

        // Bob (author) can edit his comment.
        mvc.perform(put("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Updated by author"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value("Updated by author"))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        // Regular comments are not written to audit_logs.
        Integer commentedAuditCount = jdbc.queryForObject(
                "select count(*) from audit_logs where action = 'TASK_COMMENTED'", Integer.class);
        assertEquals(0, commentedAuditCount);

        // Alice (project manager) can delete Bob's comment — recorded as moderation audit log.
        mvc.perform(delete("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(as(ALICE)))
                .andExpect(status().isNoContent());

        Integer moderatedAuditCount = jdbc.queryForObject(
                "select count(*) from audit_logs where action = 'TASK_COMMENT_DELETED' and actor_id = ?",
                Integer.class, ALICE);
        assertEquals(1, moderatedAuditCount);

        // Author deleting their own comment does not create a moderation audit log.
        MvcResult ownComment = mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Self delete"}"""))
                .andExpect(status().isCreated())
                .andReturn();
        String ownCommentId = JsonPath.read(ownComment.getResponse().getContentAsString(), "$.id");
        mvc.perform(delete("/api/tasks/{taskId}/comments/{commentId}", taskId, ownCommentId).with(as(BOB)))
                .andExpect(status().isNoContent());

        Integer totalDeletedAuditCount = jdbc.queryForObject(
                "select count(*) from audit_logs where action = 'TASK_COMMENT_DELETED'", Integer.class);
        assertEquals(1, totalDeletedAuditCount);
    }

    @Test
    void adminCannotEditOthersCommentButCanDeleteIt() throws Exception {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, 'Site Admin', 'admin@example.com', 'x', 'ADMIN', true)""", ADMIN);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", PROJECT, ADMIN);

        MvcResult result = mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Bob wrote this"}"""))
                .andExpect(status().isCreated())
                .andReturn();
        String commentId = JsonPath.read(result.getResponse().getContentAsString(), "$.id");

        RequestPostProcessor asAdmin = jwt()
                .jwt(builder -> builder.subject(ADMIN.toString()).claim("role", "ADMIN"))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));

        // Global ADMIN cannot edit another user's comment.
        mvc.perform(put("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(asAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Admin overwrite"}"""))
                .andExpect(status().isForbidden());

        // Global ADMIN can delete another user's comment.
        mvc.perform(delete("/api/tasks/{taskId}/comments/{commentId}", taskId, commentId).with(asAdmin))
                .andExpect(status().isNoContent());
    }

    @Test
    void mentionsNotifyProjectMembersOnlyWithoutDuplicatesOrSelfNotifications() throws Exception {
        // Alice mentions Bob (also assignee), Charlie, outsider Eve, and herself.
        mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"cc @bob @Charlie Day @eve @alice please check CORE-1"}"""))
                .andExpect(status().isCreated());

        // Bob gets exactly ONE notification (TASK_MENTIONED, not duplicated with TASK_COMMENTED).
        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].type").value("TASK_MENTIONED"))
                .andExpect(jsonPath("$.items[0].title").value("Mentioned you in CORE-1"));

        // Charlie gets TASK_MENTIONED.
        mvc.perform(get("/api/notifications").with(as(CHARLIE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.items[0].type").value("TASK_MENTIONED"));

        // Outsider Eve and author Alice get zero notifications.
        Integer eveCount = jdbc.queryForObject(
                "select count(*) from notifications where recipient_id = ?", Integer.class, OUTSIDER);
        Integer aliceCount = jdbc.queryForObject(
                "select count(*) from notifications where recipient_id = ?", Integer.class, ALICE);
        assertEquals(0, eveCount);
        assertEquals(0, aliceCount);

        // Plain comment without mentions notifies assignee Bob with TASK_COMMENTED.
        mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(CHARLIE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Looks ready for testing."}"""))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/notifications").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.items[0].type").value("TASK_COMMENTED"));
    }

    @Test
    void listCommentsCursorPaginatesNewestChunkFirstInChronologicalOrderAndClampsSize() throws Exception {
        for (int i = 1; i <= 5; i++) {
            mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"body":"c%d"}""".formatted(i)))
                    .andExpect(status().isCreated());
        }

        // First chunk holds the newest 2 comments, returned oldest -> newest for chat display.
        MvcResult chunk1 = mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].body").value("c4"))
                .andExpect(jsonPath("$.items[1].body").value("c5"))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty())
                .andReturn();
        String cursor1 = JsonPath.read(chunk1.getResponse().getContentAsString(), "$.nextCursor");

        // Concurrent newer comment inserted mid-scroll must NOT duplicate c4 on next cursor fetch.
        mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"c6"}"""))
                .andExpect(status().isCreated());

        MvcResult chunk2 = mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("cursor", cursor1).param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].body").value("c2"))
                .andExpect(jsonPath("$.items[1].body").value("c3"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andReturn();
        String cursor2 = JsonPath.read(chunk2.getResponse().getContentAsString(), "$.nextCursor");

        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("cursor", cursor2).param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].body").value("c1"))
                .andExpect(jsonPath("$.hasMore").value(false));

        // Oversized requests are clamped to app.pagination.comments.max-size (50).
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));

        // Invalid cursor -> 400.
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("cursor", "invalid!!!"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void inTaskCommentSearchSupportsStemmingSubstringTyposCursorAndDeniesOutsiders() throws Exception {
        for (String body : new String[]{
                "Platform migration plan approved for sprint 1",
                "Unrelated note about lunch",
                "Older platform rollback note",
                "Fixing login redirect regressions"
        }) {
            mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"body":"%s"}""".formatted(body)))
                    .andExpect(status().isCreated());
        }

        // Stemming match ("fix login" -> "Fixing login redirect regressions")
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("q", "fix login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].body").value("Fixing login redirect regressions"));

        // Substring match ("form" -> both platform comments, cursor paginated size=1)
        MvcResult page1 = mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("q", "form").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].body").value("Older platform rollback note"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty())
                .andReturn();
        String cursor = JsonPath.read(page1.getResponse().getContentAsString(), "$.nextCursor");

        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("q", "form").param("size", "1").param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].body").value("Platform migration plan approved for sprint 1"))
                .andExpect(jsonPath("$.hasMore").value(false));

        // Typo tolerance ("platfrom" -> "platform")
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(ALICE))
                        .param("q", "platfrom"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)));

        // Non-member receives 404 even with q
        mvc.perform(get("/api/tasks/{taskId}/comments", taskId).with(as(OUTSIDER))
                        .param("q", "platform"))
                .andExpect(status().isNotFound());
    }

    @Test
    void globalCommentSearchReturnsHighlightedSnippetsFiltersByProjectAndEnforcesTenancy() throws Exception {
        UUID otherProject = UUID.fromString("01f11400-0000-7000-8000-00000000e0e0");
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date, key_prefix)
                values (?, 'Outsider Project', 'desc', 'IN_PROGRESS', 'LOW', current_date, current_date + 5, 'OUT')""",
                otherProject);
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MANAGER')", otherProject, OUTSIDER);

        MvcResult otherTaskRes = mvc.perform(post("/api/tasks").with(as(OUTSIDER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Secret task","status":"TODO"}""".formatted(otherProject)))
                .andExpect(status().isCreated())
                .andReturn();
        String otherTaskId = JsonPath.read(otherTaskRes.getResponse().getContentAsString(), "$.id");

        mvc.perform(post("/api/tasks/{taskId}/comments", taskId).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Investigating the platform deployment timeout issue today"}"""))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/tasks/{taskId}/comments", otherTaskId).with(as(OUTSIDER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Secret platform deployment token"}"""))
                .andExpect(status().isCreated());

        // Blank q returns empty without error
        mvc.perform(get("/api/comments/search").with(as(ALICE)).param("q", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.hasMore").value(false));

        // Alice sees only her project's comment with Unicode highlight markers
        MvcResult hit = mvc.perform(get("/api/comments/search").with(as(ALICE))
                        .param("q", "platform deploy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].taskId").value(taskId))
                .andExpect(jsonPath("$.items[0].taskKey").value("CORE-1"))
                .andExpect(jsonPath("$.items[0].taskTitle").value("Add comments"))
                .andExpect(jsonPath("$.items[0].authorUsername").value("Bob Jones"))
                .andReturn();
        String snippet = JsonPath.read(hit.getResponse().getContentAsString(), "$.items[0].snippet");
        assertEquals(true, snippet.contains("\uE000") && snippet.contains("\uE001"),
                "Expected FTS snippet to include Unicode highlight sentinels, got: " + snippet);

        // Optional projectId filter returns empty for an unrelated project id
        mvc.perform(get("/api/comments/search").with(as(ALICE))
                        .param("q", "platform")
                        .param("projectId", otherProject.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        // Typo match in global search
        mvc.perform(get("/api/comments/search").with(as(ALICE))
                        .param("q", "platfrom"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].taskId").value(taskId));

        // Alice never sees Outsider's secret comment
        mvc.perform(get("/api/comments/search").with(as(ALICE))
                        .param("q", "token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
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
