package com.example.demo.tasks;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The HTTP contract: status codes, media types, the version handshake, and - since tasks became
 * project-scoped - the membership boundary. Runs the whole stack against a real database, so a
 * wrong status is caught here rather than by a client.
 * <p>
 * Requests are authenticated with the {@code jwt()} post-processor rather than {@code @WithMockUser}.
 * That is not a style choice: the controller resolves {@code @AuthenticationPrincipal Jwt}, and
 * {@code @WithMockUser} installs a UsernamePasswordAuthenticationToken whose principal is a plain
 * String - so the Jwt argument would resolve to null and every handler would NPE into a 500. The
 * subject claim is the user's UUID, matching what JwtConfig sets as the principal claim name.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class TaskApiTest {

    // Fixed rather than random so a failure names who was who.
    private static final UUID ALICE = UUID.fromString("01f11400-0000-7000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("01f11400-0000-7000-8000-00000000b0b0");
    private static final UUID ALICE_PROJECT = UUID.fromString("01f11400-0000-7000-8000-00000000a11d");
    private static final UUID BOB_PROJECT = UUID.fromString("01f11400-0000-7000-8000-00000000b0b1");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        // tasks.project_id is a foreign key to projects, so tasks cannot be seeded without projects
        // and members, and truncating projects and users cascades away their tasks in one statement.
        jdbc.execute("truncate table projects, users cascade");
        insertUser(ALICE, "alice");
        insertUser(BOB, "bob");
        insertProject(ALICE_PROJECT, "alice-project", ALICE);
        insertProject(BOB_PROJECT, "bob-project", BOB);
    }

    // ---------- create ----------

    @Test
    void createReturns201WithALocationHeaderAndVersionZero() throws Exception {
        MvcResult result = mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"write tests","details":"with a container","done":false}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("write tests"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(header().exists("Location"))
                .andReturn();

        // The id is server-owned and now a UUID, so Location is asserted against whatever the
        // server chose rather than against a number the test could predict.
        String id = JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        assertDoesNotThrow(() -> UUID.fromString(id), "the published id must be a UUID");
        assertEquals("/api/tasks/" + id, result.getResponse().getHeader("Location"));
    }

    @Test
    void createStoresTheTaskUnderTheAuthorizedProject() throws Exception {
        // Even if the payload attempts to smuggle an ownerId for Bob, the task is stored under
        // Alice's project, and Alice cannot create a task inside Bob's project.
        String id = create(ALICE, "mine", false, """
                {"projectId":"%s","title":"mine","details":"details","done":false,"ownerId":"%s"}"""
                .formatted(ALICE_PROJECT, BOB));

        String projectId = jdbc.queryForObject(
                "select project_id::text from tasks where id = ?::uuid", String.class, id);
        assertEquals(ALICE_PROJECT.toString(), projectId);

        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"intrude","details":"d","done":false}"""
                                .formatted(BOB_PROJECT)))
                .andExpect(status().isNotFound());
    }

    @Test
    void createRejectsABlankTitle() throws Exception {
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"   ","details":"d","done":false}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void createRejectsAnOmittedDoneRatherThanDefaultingIt() throws Exception {
        // A missing "done" used to be coerced to false, silently marking the task pending.
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"no done","details":"d"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonIsA400NotA500() throws Exception {
        // Guards the catch-all exception handler: if it ever outranks Spring's own advice,
        // every one of these becomes a 500.
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\": bad json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    // ---------- read ----------

    @Test
    void findByIdReturnsTheTask() throws Exception {
        String id = create(ALICE, "findable", false);

        mvc.perform(get("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("findable"));
    }

    @Test
    void findByIdReturns404NotAServerError() throws Exception {
        mvc.perform(get("/api/tasks/{id}", UUID.randomUUID()).with(as(ALICE)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Task not found"));
    }

    @Test
    void anUnparseableIdIsA400NotA500() throws Exception {
        // The path variable is a UUID now, so a client can hand the binder something that is not
        // one. That must reach Spring's own 400, not fall through to the catch-all as a 500.
        mvc.perform(get("/api/tasks/{id}", "not-a-uuid").with(as(ALICE)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void listReturnsNewestFirst() throws Exception {
        create(ALICE, "first", false);
        create(ALICE, "second", false);
        create(ALICE, "third", false);

        mvc.perform(get("/api/tasks").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.content[0].title").value("third"))
                .andExpect(jsonPath("$.content[2].title").value("first"))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(1));
    }

    @Test
    void listSupportsPaginationAndPageMetadata() throws Exception {
        create(ALICE, "first", false);
        create(ALICE, "second", false);
        create(ALICE, "third", false);

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].title").value("third"))
                .andExpect(jsonPath("$.content[1].title").value("second"))
                .andExpect(jsonPath("$.page.size").value(2))
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(2));

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("first"))
                .andExpect(jsonPath("$.page.size").value(2))
                .andExpect(jsonPath("$.page.number").value(1))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(2));
    }

    // "done" is boxed so it has three states, not two: absent means no filter at all, which is
    // what replaced the old /done and /pending routes.
    @Test
    void theDoneParameterFiltersTheListAndOmittingItDoesNot() throws Exception {
        create(ALICE, "finished", true);
        create(ALICE, "outstanding", false);

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("done", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("finished"));
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("done", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("outstanding"));
        mvc.perform(get("/api/tasks").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));
    }

    @Test
    void searchByTitleIgnoresCase() throws Exception {
        create(ALICE, "Buy Milk", false);

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("title", "buy milk"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    void titleAndDoneNarrowTheListTogether() throws Exception {
        String milk = create(ALICE, "buy milk", false);
        create(ALICE, "buy bread", false);
        markDone(ALICE, milk, 0);

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("title", "buy milk").param("done", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("title", "buy milk").param("done", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    // A query parameter Spring cannot bind must reach its own 400, not fall through to the
    // catch-all handler and surface as a 500.
    @Test
    void anUnparseableDoneParameterIsA400NotA500() throws Exception {
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("done", "maybe"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    // ---------- the ownership boundary ----------

    // Every one of these answers 404 rather than 403. A 403 would confirm the row exists, which
    // hands a caller an enumeration oracle over other people's data - the same reasoning that
    // makes all five refresh-token failure branches return an identical 401.

    @Test
    void anotherOwnersTaskIsNotFound() throws Exception {
        String hers = create(ALICE, "alice's secret", false);

        mvc.perform(get("/api/tasks/{id}", hers).with(as(BOB)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Task not found"));
    }

    @Test
    void theListContainsOnlyTheCallersOwnTasks() throws Exception {
        create(ALICE, "alice one", false);
        create(ALICE, "alice two", false);
        create(BOB, "bob one", false);

        mvc.perform(get("/api/tasks").with(as(BOB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("bob one"));
    }

    @Test
    void aTitleSearchDoesNotLeakAnotherOwnersTasks() throws Exception {
        create(ALICE, "buy milk", false);

        // Bob guesses a title that exists - for someone else. The project membership predicate
        // is not optional, so the filter cannot widen the result past his own rows.
        mvc.perform(get("/api/tasks").with(as(BOB)).param("title", "buy milk"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    @Test
    void anotherOwnersTaskCannotBeReplaced() throws Exception {
        String hers = create(ALICE, "alice's task", false);

        mvc.perform(put("/api/tasks/{id}", hers).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"stolen","details":"d","done":true,"version":0}"""))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/tasks/{id}", hers).with(as(ALICE)))
                .andExpect(jsonPath("$.title").value("alice's task"))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void anotherOwnersTaskCannotBePatched() throws Exception {
        String hers = create(ALICE, "alice's task", false);

        mvc.perform(patch("/api/tasks/{id}/done", hers).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true,"version":0}"""))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/tasks/{id}", hers).with(as(ALICE)))
                .andExpect(jsonPath("$.done").value(false));
    }

    @Test
    void anotherOwnersTaskCannotBeDeleted() throws Exception {
        String hers = create(ALICE, "alice's task", false);

        mvc.perform(delete("/api/tasks/{id}", hers).with(as(BOB)).param("version", "0"))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/tasks/{id}", hers).with(as(ALICE)))
                .andExpect(status().isOk());
    }

    // ---------- set done ----------

    @Test
    void patchMovesOnlyDone() throws Exception {
        String id = create(ALICE, "unchanged title", false);

        mvc.perform(patch("/api/tasks/{id}/done", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true,"version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("unchanged title"))
                .andExpect(jsonPath("$.details").value("details"))
                .andExpect(jsonPath("$.done").value(true))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void patchAtAStaleVersionIsRejectedAsAConflict() throws Exception {
        String id = create(ALICE, "contended", false);
        markDone(ALICE, id, 0);

        // Second writer still holds version 0. Without the check this would silently
        // overwrite the first write.
        mvc.perform(patch("/api/tasks/{id}/done", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":false,"version":0}"""))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Conflicting change"));

        mvc.perform(get("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(jsonPath("$.done").value(true));
    }

    @Test
    void patchWithoutAVersionIsRejected() throws Exception {
        String id = create(ALICE, "needs a version", false);

        mvc.perform(patch("/api/tasks/{id}/done", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true}"""))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchToAMissingTaskIs404NotAConflict() throws Exception {
        mvc.perform(patch("/api/tasks/{id}/done", UUID.randomUUID()).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true,"version":0}"""))
                .andExpect(status().isNotFound());
    }

    // ---------- full replace ----------

    // PUT carries the whole task in the body, version included - same spelling as PATCH.
    // DELETE has no body, so it takes the version as a query parameter instead.
    @Test
    void putAtTheCurrentVersionSucceedsAndAdvancesIt() throws Exception {
        String id = create(ALICE, "before", false);

        mvc.perform(put("/api/tasks/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"after","details":"edited","done":true,"version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("after"))
                .andExpect(jsonPath("$.details").value("edited"))
                .andExpect(jsonPath("$.done").value(true))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void putAtAStaleVersionIsRejectedAsAConflict() throws Exception {
        String id = create(ALICE, "contended", false);
        markDone(ALICE, id, 0);

        mvc.perform(put("/api/tasks/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"lost update","details":"d","done":false,"version":0}"""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Conflicting change"));

        mvc.perform(get("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(jsonPath("$.title").value("contended"));
    }

    @Test
    void putWithoutAVersionIsRejected() throws Exception {
        String id = create(ALICE, "needs a version", false);

        mvc.perform(put("/api/tasks/{id}", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"x","details":"d","done":true}"""))
                .andExpect(status().isBadRequest());
    }

    @Test
    void putToAMissingTaskIs404NotAConflict() throws Exception {
        mvc.perform(put("/api/tasks/{id}", UUID.randomUUID()).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"x","details":"d","done":true,"version":0}"""))
                .andExpect(status().isNotFound());
    }

    // ---------- delete ----------

    @Test
    void deleteAtTheCurrentVersionReturns204AndTheTaskIsGone() throws Exception {
        String id = create(ALICE, "delete me", false);

        mvc.perform(delete("/api/tasks/{id}", id).with(as(ALICE)).param("version", "0"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(status().isNotFound());
    }

    @Test
    void deleteAtAStaleVersionIsRejectedAsAConflict() throws Exception {
        String id = create(ALICE, "contended", false);
        markDone(ALICE, id, 0);

        mvc.perform(delete("/api/tasks/{id}", id).with(as(ALICE)).param("version", "0"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(status().isOk());
    }

    @Test
    void deleteWithoutAVersionIsRejected() throws Exception {
        String id = create(ALICE, "needs a version", false);

        mvc.perform(delete("/api/tasks/{id}", id).with(as(ALICE)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deleteOfAMissingTaskIs404() throws Exception {
        mvc.perform(delete("/api/tasks/{id}", UUID.randomUUID()).with(as(ALICE)).param("version", "0"))
                .andExpect(status().isNotFound());
    }

    // ---------- workflow status, priority, and task keys ----------

    @Test
    void createWithStatusAndPriorityAssignsIndependentSequentialTaskKeys() throws Exception {
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"first","status":"IN_PROGRESS","priority":"HIGH"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.priority").value("HIGH"))
                .andExpect(jsonPath("$.done").value(false))
                .andExpect(jsonPath("$.taskNumber").value(1))
                .andExpect(jsonPath("$.taskKey").value("PRJ-1"));

        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"second","status":"DONE","priority":"URGENT"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.priority").value("URGENT"))
                .andExpect(jsonPath("$.done").value(true))
                .andExpect(jsonPath("$.taskNumber").value(2))
                .andExpect(jsonPath("$.taskKey").value("PRJ-2"));

        // Bob's project has its own independent counter starting at 1.
        mvc.perform(post("/api/tasks").with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"bob first","status":"BACKLOG"}"""
                                .formatted(BOB_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("BACKLOG"))
                .andExpect(jsonPath("$.priority").value("NONE"))
                .andExpect(jsonPath("$.taskNumber").value(1))
                .andExpect(jsonPath("$.taskKey").value("PRJ-1"));
    }

    @Test
    void listFiltersByStatusPriorityAndProjectId() throws Exception {
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"t1","status":"IN_PROGRESS","priority":"URGENT"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"t2","status":"BACKLOG","priority":"LOW"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/tasks").with(as(ALICE)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"t3","status":"IN_PROGRESS","priority":"LOW"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("status", "IN_PROGRESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("priority", "URGENT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("t1"));

        mvc.perform(get("/api/tasks").with(as(ALICE))
                        .param("projectId", ALICE_PROJECT.toString())
                        .param("status", "IN_PROGRESS")
                        .param("priority", "LOW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("t3"));
    }

    @Test
    void patchStatusUpdatesStatusPriorityDoneAndEnforcesAuthAndOptimisticLock() throws Exception {
        String id = create(ALICE, "workflow", false);

        mvc.perform(patch("/api/tasks/{id}/status", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"status":"DONE","priority":"HIGH"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.priority").value("HIGH"))
                .andExpect(jsonPath("$.done").value(true))
                .andExpect(jsonPath("$.version").value(1));

        // Stale version -> 409 Conflict
        mvc.perform(patch("/api/tasks/{id}/status", id).with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"status":"TODO"}"""))
                .andExpect(status().isConflict());

        // Non-member -> 404 Not Found
        mvc.perform(patch("/api/tasks/{id}/status", id).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":1,"status":"CANCELLED"}"""))
                .andExpect(status().isNotFound());

        // Add Bob as a non-assignee MEMBER -> 403 Forbidden
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')",
                ALICE_PROJECT, BOB);
        mvc.perform(patch("/api/tasks/{id}/status", id).with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":1,"status":"IN_REVIEW"}"""))
                .andExpect(status().isForbidden());
    }

    @Test
    void concurrentCreatesAllocateDistinctSequentialTaskNumbers() throws Exception {
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> numbers = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    MvcResult res = mvc.perform(post("/api/tasks").with(as(ALICE))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("""
                                            {"projectId":"%s","title":"concurrent-%d","status":"TODO"}"""
                                            .formatted(ALICE_PROJECT, idx)))
                            .andExpect(status().isCreated())
                            .andReturn();
                    int taskNumber = JsonPath.read(res.getResponse().getContentAsString(), "$.taskNumber");
                    numbers.add(taskNumber);
                    return null;
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        Set<Integer> expected = Set.of(1, 2, 3, 4, 5, 6, 7, 8);
        assertEquals(expected, new HashSet<>(numbers));
    }

    @Test
    void createWithoutAssigneeLeavesTaskUnassigned() throws Exception {
        mvc.perform(post("/api/tasks").with(as(ALICE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"unassigned-manager","status":"TODO"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assigneeId").value(nullValue()));

        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')",
                ALICE_PROJECT, BOB);
        mvc.perform(post("/api/tasks").with(as(BOB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":"%s","title":"unassigned-member","status":"TODO"}"""
                                .formatted(ALICE_PROJECT)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assigneeId").value(nullValue()));
    }

    // ---------- helpers ----------

    /**
     * Authenticates as one user. JwtConfig sets "sub" as the principal claim name, so the
     * subject here is exactly what AppSecurityContext reads back as the caller's user id.
     */
    private static RequestPostProcessor as(UUID userId) {
        return jwt().jwt(builder -> builder.subject(userId.toString()));
    }

    private static UUID projectOf(UUID userId) {
        return ALICE.equals(userId) ? ALICE_PROJECT : BOB_PROJECT;
    }

    @Test
    void searchSupportsAssigneeUsernameAssigneeFilterPartialQueryAndSummaryCounts() throws Exception {
        // Add Bob as member of Alice's project
        jdbc.update("insert into projects_users (project_id, user_id, role) values (?, ?, 'MEMBER')", ALICE_PROJECT, BOB);

        create(ALICE, "Fix login redirect", false, """
                {"projectId":"%s","title":"Fix login redirect","status":"TODO","assigneeId":"%s"}"""
                .formatted(ALICE_PROJECT, ALICE));
        create(ALICE, "Close sprint", true, """
                {"projectId":"%s","title":"Close sprint","status":"DONE","assigneeId":"%s"}"""
                .formatted(ALICE_PROJECT, ALICE));
        create(ALICE, "Write API docs", false, """
                {"projectId":"%s","title":"Write API docs","status":"IN_PROGRESS","assigneeId":"%s"}"""
                .formatted(ALICE_PROJECT, BOB));

        // assigneeId filter + assigneeUsername populated directly on response
        mvc.perform(get("/api/tasks").with(as(ALICE))
                        .param("assigneeId", BOB.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Write API docs"))
                .andExpect(jsonPath("$.content[0].assigneeUsername").value("bob"));

        // Partial case-insensitive q search matches both title and taskKey
        mvc.perform(get("/api/tasks").with(as(ALICE))
                        .param("q", "login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Fix login redirect"));

        mvc.perform(get("/api/tasks").with(as(ALICE))
                        .param("q", "prj-3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].taskKey").value("PRJ-3"));

        // Summary counts across Alice's workspace: 1 openMine, 1 doneMine, 2 openAll
        mvc.perform(get("/api/tasks/summary").with(as(ALICE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openMine").value(1))
                .andExpect(jsonPath("$.doneMine").value(1))
                .andExpect(jsonPath("$.openAll").value(2));
    }

    @Test
    void hybridSearchRanksKeysTitleDetailsStemmingPrefixSubstringsAndTyposWithTenantIsolation() throws Exception {
        // Alice's tasks (keyPrefix defaults to 'PRJ')
        create(ALICE, "PRJ-1 reference note", false, """
                {"projectId":"%s","title":"PRJ-1 reference note","details":"Unrelated description","status":"TODO"}"""
                .formatted(ALICE_PROJECT));
        create(ALICE, "Fixed the authentication login timeout", false, """
                {"projectId":"%s","title":"Fixed the authentication login timeout","details":"Handles oauth retries","status":"TODO"}"""
                .formatted(ALICE_PROJECT));
        create(ALICE, "Update onboarding checklist", false, """
                {"projectId":"%s","title":"Update onboarding checklist","details":"Platform migration notes for login flow","status":"TODO"}"""
                .formatted(ALICE_PROJECT));
        create(ALICE, "Platform core refactor", false, """
                {"projectId":"%s","title":"Platform core refactor","details":"Cleanup old handlers","status":"TODO"}"""
                .formatted(ALICE_PROJECT));
        // Bob's private task — must never leak to Alice under any match branch
        create(BOB, "Platform authentication login secret", false, """
                {"projectId":"%s","title":"Platform authentication login secret","details":"PRJ-1 internal secret","status":"TODO"}"""
                .formatted(BOB_PROJECT));

        // 1. Exact task key ranks #1 ahead of title mentions of "PRJ-1"
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "PRJ-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].taskKey").value("PRJ-1"));

        // 2. Stemming & multi-word out-of-order match ("fix login" ranks "Fixed the authentication login timeout" #1)
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "fix login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].title").value("Fixed the authentication login timeout"));

        // 3. Live prefix matching ("auth" -> "authentication")
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "auth"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Fixed the authentication login timeout"));

        // 4. Title match ranks above details-only match ("platform")
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "platform"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].title").value("Platform core refactor"))
                .andExpect(jsonPath("$.content[1].title").value("Update onboarding checklist"));

        // 5. Mid-word substring ("form" -> "platform")
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "form"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].title").value("Platform core refactor"));

        // 6. Typo tolerance ("platfrom" -> "platform", "logni" -> "login")
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "platfrom"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].title").value("Platform core refactor"));

        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "logni"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].title").value("Fixed the authentication login timeout"));

        // 7. Malformed / punctuation-heavy query never errors out
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "foo & (bar):* 'test'"))
                .andExpect(status().isOk());

        // 8. Tenant isolation: Alice searching Bob's unique word gets 0 matches
        mvc.perform(get("/api/tasks").with(as(ALICE)).param("q", "secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    private void insertUser(UUID id, String name) {
        jdbc.update("""
                insert into users (id, username, email, password_hash, role, enabled)
                values (?, ?, ?, 'x', 'USER', true)""", id, name, name + "@example.com");
    }

    private void insertProject(UUID projectId, String name, UUID managerId) {
        jdbc.update("""
                insert into projects (id, name, description, status, priority, start_date, due_date)
                values (?, ?, 'test project', 'IN_PROGRESS', 'MEDIUM', current_date, current_date)""",
                projectId, name);
        jdbc.update("""
                insert into projects_users (project_id, user_id, role)
                values (?, ?, 'MANAGER')""",
                projectId, managerId);
    }

    // JSON is written out by hand rather than serialised from the request records: the point of
    // these tests is the wire format, and building the body with the same mapper the server
    // parses it with would hide a mismatch instead of catching it.
    private String create(UUID owner, String title, boolean done) throws Exception {
        return create(owner, title, done, """
                {"projectId":"%s","title":"%s","details":"details","done":%s}"""
                .formatted(projectOf(owner), title, done));
    }

    private String create(UUID owner, String title, boolean done, String body) throws Exception {
        MvcResult result = mvc.perform(post("/api/tasks").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private void markDone(UUID owner, String id, long version) throws Exception {
        mvc.perform(patch("/api/tasks/{id}/done", id).with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"done":true,"version":%d}""".formatted(version)))
                .andExpect(status().isOk());
    }
}
