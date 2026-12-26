package com.example.demo.project;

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

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class ProjectApiTest {

    private static final UUID ALICE = UUID.fromString("01f11400-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11400-0000-7000-8000-00000000b0b0");
    private static final UUID CHARLIE = UUID.fromString("01f11400-0000-7000-8000-00000000c0c0");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.execute("truncate table audit_logs, projects, users cascade");
        insertUser(ALICE, "alice");
        insertUser(BOB, "bob");
        insertUser(CHARLIE, "charlie");
    }

    @Test
    void createReturns201WithProjectLocationAndMakesCallerManager() throws Exception {
        MvcResult result = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Core Platform","description":"v1","priority":"HIGH","status":"IN_PROGRESS",
                                 "startDate":"2026-10-01","dueDate":"2026-11-01"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Core Platform"))
                .andExpect(jsonPath("$.role").value("MANAGER"))
                .andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(header().exists("Location"))
                .andReturn();

        String id = JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        assertEquals("/api/projects/" + id, result.getResponse().getHeader("Location"));
    }

    @Test
    void createRejectsDueDateEarlierThanStartDateAs400() throws Exception {
        mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Inverted","priority":"LOW","status":"PLANNED",
                                 "startDate":"2026-11-10","dueDate":"2026-10-01"}"""))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void anotherUsersProjectIs404Never403() throws Exception {
        String id = createProject(ALICE, "Secret");

        mvc.perform(get("/api/projects/{id}", id).with(as(BOB)))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/projects/{id}", id).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Tampered","priority":"HIGH","status":"IN_PROGRESS","version":0}"""))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/projects/{id}", id).with(as(BOB)).param("version", "0"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/projects/{id}/activity", id).with(as(BOB)))
                .andExpect(status().isNotFound());
    }

    @Test
    void updateBumpsVersionAndRejectsStaleWritesWith409() throws Exception {
        String id = createProject(ALICE, "Initial");

        mvc.perform(put("/api/projects/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Renamed","description":"updated","priority":"URGENT",
                                 "status":"IN_PROGRESS","version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed"))
                .andExpect(jsonPath("$.version").value(1));

        mvc.perform(put("/api/projects/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Stale overwrite","priority":"LOW","status":"COMPLETED","version":0}"""))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void memberCanReadProjectButCannotUpdateOrDeleteIt() throws Exception {
        String id = createProject(ALICE, "Shared");

        mvc.perform(post("/api/projects/{id}/members", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"bob@example.com","role":"MEMBER"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(BOB.toString()))
                .andExpect(jsonPath("$.role").value("MEMBER"));

        mvc.perform(get("/api/projects/{id}", id).with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andExpect(jsonPath("$.memberCount").value(2));

        mvc.perform(put("/api/projects/{id}", id).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Unauthorized edit","priority":"LOW","status":"PLANNED","version":0}"""))
                .andExpect(status().isForbidden());

        mvc.perform(delete("/api/projects/{id}", id).with(as(BOB)).param("version", "0"))
                .andExpect(status().isForbidden());
    }

    @Test
    void soleManagerCannotBeRemovedOrDemoted() throws Exception {
        String id = createProject(ALICE, "Solo Managed");

        mvc.perform(delete("/api/projects/{id}/members/{userId}", id, ALICE).with(as(ALICE)))
                .andExpect(status().isConflict());

        mvc.perform(put("/api/projects/{id}/members/{userId}/role", id, ALICE).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"role":"MEMBER"}"""))
                .andExpect(status().isConflict());
    }

    @Test
    void activityEndpointReturnsRecordedProjectEventsWithCursorPagination() throws Exception {
        String id = createProject(ALICE, "Audited");

        mvc.perform(post("/api/projects/{id}/members", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(CHARLIE)))
                .andExpect(status().isOk());

        MvcResult page1 = mvc.perform(get("/api/projects/{id}/activity", id).with(as(ALICE))
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].action").value("MEMBER_ADDED"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty())
                .andReturn();
        String cursor = JsonPath.read(page1.getResponse().getContentAsString(), "$.nextCursor");

        mvc.perform(get("/api/projects/{id}/activity", id).with(as(ALICE))
                        .param("cursor", cursor).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].action").value("PROJECT_CREATED"))
                .andExpect(jsonPath("$.hasMore").value(false));

        mvc.perform(get("/api/projects/{id}/activity", id).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[*].action", hasItem("PROJECT_CREATED")))
                .andExpect(jsonPath("$.items[*].action", hasItem("MEMBER_ADDED")));

        mvc.perform(get("/api/projects/{id}/activity", id).with(as(ALICE))
                        .param("cursor", "bad-cursor"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createAutoDerivesAndAcceptsCustomKeyPrefixAndRejectsInvalidOnes() throws Exception {
        mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Core Platform","description":"v1","priority":"HIGH","status":"IN_PROGRESS"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.keyPrefix").value("CP"));

        mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Engineering","description":"v1","priority":"HIGH","status":"IN_PROGRESS",
                                 "keyPrefix":"eng"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.keyPrefix").value("ENG"));

        for (String badPrefix : new String[]{"1BAD", "A", "WAYTOOLONGPREFIX"}) {
            mvc.perform(post("/api/projects").with(as(ALICE))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"Bad","priority":"LOW","status":"PLANNED","keyPrefix":"%s"}"""
                                    .formatted(badPrefix)))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        }
    }

    @Test
    void updateKeyPrefixSucceedsAndBumpsVersion() throws Exception {
        String id = createProject(ALICE, "Prefix Change");

        mvc.perform(put("/api/projects/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Prefix Change","priority":"MEDIUM","status":"IN_PROGRESS",
                                 "keyPrefix":"NEWKEY","version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keyPrefix").value("NEWKEY"))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void removingMemberUnassignsTheirTasks() throws Exception {
        String projectId = createProject(ALICE, "Unassign On Remove");

        mvc.perform(post("/api/projects/{id}/members", projectId).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());

        MvcResult createdTask = mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Owned by Bob","status":"TODO","assigneeId":"%s"}"""
                                .formatted(projectId, BOB)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assigneeId").value(BOB.toString()))
                .andReturn();
        String taskId = JsonPath.read(createdTask.getResponse().getContentAsString(), "$.id");

        mvc.perform(delete("/api/projects/{id}/members/{userId}", projectId, BOB).with(as(ALICE)))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/tasks/{id}", taskId).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeId").value(nullValue()));
    }

    @Test
    void listProjectsReturnsFullMemberCountsAcrossMultipleProjects() throws Exception {
        String p1 = createProject(ALICE, "Alpha");
        String p2 = createProject(ALICE, "Beta");

        mvc.perform(post("/api/projects/{id}/members", p1).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/projects/{id}/members", p1).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(CHARLIE)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/projects/{id}/members", p2).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());

        // Bob belongs to both projects; batch aggregates must load ALL members of each project
        // so memberCount is 3 (Alpha) and 2 (Beta) without collection join fetch pagination.
        mvc.perform(get("/api/projects").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.content[?(@.name == 'Alpha')].memberCount", hasItem(3)))
                .andExpect(jsonPath("$.content[?(@.name == 'Alpha')].role", hasItem("MEMBER")))
                .andExpect(jsonPath("$.content[?(@.name == 'Beta')].memberCount", hasItem(2)))
                .andExpect(jsonPath("$.content[?(@.name == 'Beta')].role", hasItem("MEMBER")));
    }

    @Test
    void listProjectsSupportsPartialCaseInsensitiveSearchPaginationAndTaskCounts() throws Exception {
        String p1 = createProject(ALICE, "Core Platform");
        createProject(ALICE, "Mobile App");
        createProject(ALICE, "Platform Ops");

        // Add tasks to Core Platform: 1 TODO, 1 IN_PROGRESS, 1 DONE
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Backlog item","status":"TODO"}""".formatted(p1)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Active item","status":"IN_PROGRESS"}""".formatted(p1)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Done item","status":"DONE"}""".formatted(p1)))
                .andExpect(status().isCreated());

        // Partial case-insensitive search backed by pg_trgm
        mvc.perform(get("/api/projects").with(as(ALICE))
                        .param("name", "plat"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.content[?(@.name == 'Core Platform')].totalTaskCount", hasItem(3)))
                .andExpect(jsonPath("$.content[?(@.name == 'Core Platform')].openTaskCount", hasItem(2)))
                .andExpect(jsonPath("$.content[?(@.name == 'Core Platform')].startedTaskCount", hasItem(1)))
                .andExpect(jsonPath("$.content[?(@.name == 'Core Platform')].doneTaskCount", hasItem(1)));

        // Pagination
        mvc.perform(get("/api/projects").with(as(ALICE))
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(2));

        // Single project read also includes accurate task counts
        mvc.perform(get("/api/projects/{id}", p1).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(3))
                .andExpect(jsonPath("$.openTaskCount").value(2))
                .andExpect(jsonPath("$.startedTaskCount").value(1))
                .andExpect(jsonPath("$.doneTaskCount").value(1));
    }

    private String createProject(UUID owner, String name) throws Exception {
        MvcResult result = mvc.perform(post("/api/projects").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","description":"desc","priority":"MEDIUM","status":"IN_PROGRESS",
                                 "startDate":"2026-10-01","dueDate":"2026-11-01"}""".formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(builder -> builder.subject(userId.toString()));
    }

    private void insertUser(UUID id, String name) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', 'USER', true)""", id, name, name + "@example.com");
    }
}
