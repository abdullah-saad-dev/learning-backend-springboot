package com.example.demo;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class ConditionalGetEtagIntegrationTest {

    private static final UUID ALICE = UUID.fromString("01f11a00-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11a00-0000-7000-8000-00000000b0b0");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("truncate table outbox_events, notifications, task_comments, audit_logs, tasks, projects, users cascade");
        jdbc.update("insert into users (id, username, email, password_hash, role, enabled) values (?, 'alice', 'alice@example.com', 'x', 'USER', true)", ALICE);
        jdbc.update("insert into users (id, username, email, password_hash, role, enabled) values (?, 'bob', 'bob@example.com', 'x', 'USER', true)", BOB);
    }

    @Test
    void taskGetReturnsEtag304AndInvalidatesOnVersionOrAssigneeRename() throws Exception {
        UUID projectId = createProjectWithBob();

        String taskBody = mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"ETag task","status":"TODO","assigneeId":"%s"}""".formatted(projectId, BOB)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID taskId = UUID.fromString(JsonPath.read(taskBody, "$.id"));
        long version = ((Number) JsonPath.read(taskBody, "$.version")).longValue();

        MvcResult first = mvc.perform(get("/api/tasks/" + taskId).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-cache")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("private")))
                .andExpect(jsonPath("$.assigneeUsername").value("bob"))
                .andReturn();
        String etag = first.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).matches("^\"[^\"]+\"$");

        // Matching If-None-Match -> 304 Not Modified with empty body
        mvc.perform(get("/api/tasks/" + taskId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-cache")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("private")))
                .andExpect(content().string(""));

        // Task mutation bumps version -> old ETag returns 200 with new ETag
        mvc.perform(patch("/api/tasks/" + taskId + "/done").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true,"version":%d}""".formatted(version)))
                .andExpect(status().isOk());

        MvcResult afterDone = mvc.perform(get("/api/tasks/" + taskId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.done").value(true))
                .andReturn();
        String etagAfterDone = afterDone.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etagAfterDone).isNotEqualTo(etag).matches("^\"[^\"]+\"$");

        // Assignee rename changes assigneeUsername without bumping tasks.version -> ETag still changes
        mvc.perform(put("/auth/me").with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"bobby-renamed","bio":"hi"}"""))
                .andExpect(status().isOk());

        MvcResult afterRename = mvc.perform(get("/api/tasks/" + taskId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etagAfterDone))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigneeUsername").value("bobby-renamed"))
                .andReturn();
        String etagAfterRename = afterRename.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etagAfterRename).isNotEqualTo(etagAfterDone).matches("^\"[^\"]+\"$");
    }

    @Test
    void projectGetReturnsEtag304AndInvalidatesOnTaskCountsOrProjectUpdate() throws Exception {
        UUID projectId = createProjectWithBob();

        MvcResult first = mvc.perform(get("/api/projects/" + projectId).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-cache")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("private")))
                .andReturn();
        String etag = first.getResponse().getHeader(HttpHeaders.ETAG);
        long version = ((Number) JsonPath.read(first.getResponse().getContentAsString(), "$.version")).longValue();
        assertThat(etag).matches("^\"[^\"]+\"$");

        // Matching If-None-Match -> 304 Not Modified with empty body
        mvc.perform(get("/api/projects/" + projectId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(content().string(""));

        // Creating a task changes totalTaskCount without bumping projects.version -> ETag still changes
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"Count task","status":"TODO"}""".formatted(projectId)))
                .andExpect(status().isCreated());

        MvcResult afterTask = mvc.perform(get("/api/projects/" + projectId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(1))
                .andReturn();
        String etagAfterTask = afterTask.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etagAfterTask).isNotEqualTo(etag).matches("^\"[^\"]+\"$");

        // Updating project metadata bumps version -> ETag changes again
        mvc.perform(put("/api/projects/" + projectId).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"ETag Project Renamed","description":"desc","priority":"HIGH","status":"IN_PROGRESS","version":%d}"""
                                .formatted(version)))
                .andExpect(status().isOk());

        MvcResult afterUpdate = mvc.perform(get("/api/projects/" + projectId).with(as(ALICE))
                        .header(HttpHeaders.IF_NONE_MATCH, etagAfterTask))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ETag Project Renamed"))
                .andReturn();
        String etagAfterUpdate = afterUpdate.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etagAfterUpdate).isNotEqualTo(etagAfterTask).matches("^\"[^\"]+\"$");
    }

    private UUID createProjectWithBob() throws Exception {
        String body = mvc.perform(post("/api/projects").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"ETag Project","description":"desc","priority":"MEDIUM","status":"IN_PROGRESS"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(JsonPath.read(body, "$.id"));
        mvc.perform(post("/api/projects/" + projectId + "/members").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":"%s","role":"MEMBER"}""".formatted(BOB)))
                .andExpect(status().isOk());
        return projectId;
    }

    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(j -> j.subject(userId.toString()).claim("role", "USER"));
    }
}
