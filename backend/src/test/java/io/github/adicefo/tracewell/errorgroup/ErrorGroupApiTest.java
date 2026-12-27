package io.github.adicefo.tracewell.errorgroup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class ErrorGroupApiTest extends ApiTestSupport {

    private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");

    @Autowired
    JdbcTemplate jdbc;

    String token;
    String projectId;

    @BeforeEach
    void createOwnProject() throws Exception {
        token = newUserToken();
        projectId = createProject(token, "app");
    }

    @Test
    void errorsAreGroupedAtIngestionAndCanBeDrilledInto() throws Exception {
        String key = createApiKey(token, projectId);
        mvc.perform(json(post("/api/ingest"), """
                        {"entries": [
                          {"timestamp": "2026-01-01T12:00:00Z", "level": "ERROR", "message": "Discount failed for order 1",
                           "exceptionClass": "java.lang.NullPointerException",
                           "stackTrace": "java.lang.NullPointerException: a\\n\\tat com.shop.Discounts.apply(Discounts.java:21)\\n\\tat com.shop.Orders.place(Orders.java:50)"},
                          {"timestamp": "2026-01-01T12:00:02Z", "level": "fatal", "message": "Discount failed for order 2",
                           "exceptionClass": "java.lang.NullPointerException",
                           "stackTrace": "java.lang.NullPointerException: b\\n\\tat com.shop.Discounts.apply(Discounts.java:25)\\n\\tat com.shop.Orders.place(Orders.java:51)"},
                          {"timestamp": "2026-01-01T12:00:01Z", "level": "ERROR", "message": "Discount failed for order 3",
                           "exceptionClass": "java.lang.NullPointerException",
                           "stackTrace": "java.lang.NullPointerException\\n\\tat com.shop.Discounts.apply(Discounts.java:21)\\n\\tat com.shop.Orders.place(Orders.java:50)"},
                          {"timestamp": "2026-01-01T11:00:00Z", "level": "ERROR", "message": "Could not save order 42"},
                          {"timestamp": "2026-01-01T11:30:00Z", "level": "ERROR", "message": "Could not save order 43"},
                          {"timestamp": "2026-01-01T12:00:03Z", "level": "WARN", "message": "Slow payment",
                           "exceptionClass": "java.net.SocketTimeoutException", "stackTrace": "\\tat com.shop.Payments.charge(Payments.java:9)"},
                          {"timestamp": "2026-01-01T12:00:04Z", "level": "INFO", "message": "Order placed"}
                        ]}
                        """).header("X-API-Key", key))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> rowCount() == 7);

        String groups = body(list());
        assertThat(JsonPath.<List<String>>read(groups, "$.items[*].title")).containsExactly(
                "NullPointerException in Discounts.apply", "Could not save order <num>");
        assertThat(JsonPath.<List<Integer>>read(groups, "$.items[*].occurrenceCount")).containsExactly(3, 2);
        assertThat(JsonPath.<String>read(groups, "$.items[0].firstSeen")).isEqualTo("2026-01-01T12:00:00Z");
        assertThat(JsonPath.<String>read(groups, "$.items[0].lastSeen")).isEqualTo("2026-01-01T12:00:02Z");
        assertThat(JsonPath.<Object>read(groups, "$.nextCursor")).isNull();
        // WARN and INFO are not grouped.
        assertThat(jdbc.queryForList("SELECT level FROM log_entries WHERE project_id = ?::uuid AND fingerprint IS NULL",
                String.class, projectId)).containsExactlyInAnyOrder("WARN", "INFO");

        String groupId = JsonPath.read(groups, "$.items[0].id");
        String drillDown = body(logs(groupId));
        assertThat(JsonPath.<String>read(drillDown, "$.group.id")).isEqualTo(groupId);
        assertThat(JsonPath.<String>read(drillDown, "$.group.title")).isEqualTo("NullPointerException in Discounts.apply");
        assertThat(JsonPath.<Integer>read(drillDown, "$.group.occurrenceCount")).isEqualTo(3);
        assertThat(JsonPath.<List<String>>read(drillDown, "$.items[*].message")).containsExactly(
                "Discount failed for order 2", "Discount failed for order 3", "Discount failed for order 1");
        assertThat(JsonPath.<String>read(drillDown, "$.items[0].stackTrace")).contains("Discounts.java:25");
        assertThat(JsonPath.<Object>read(drillDown, "$.nextCursor")).isNull();
    }

    @Test
    void projectWithoutErrorsHasNoGroups() throws Exception {
        list().andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    @Test
    void groupListPagesWithoutDuplicatesOrGaps() throws Exception {
        for (int i = 0; i < 5; i++) {
            insertGroup(projectId, "%064x".formatted(i), NOON.minusSeconds(i / 2));
        }
        List<String> all = JsonPath.read(body(list()), "$.items[*].id");
        assertThat(all).hasSize(5);

        List<String> paged = new ArrayList<>();
        String cursor = null;
        do {
            String page = body(cursor == null ? list("limit", "2") : list("limit", "2", "cursor", cursor));
            paged.addAll(JsonPath.read(page, "$.items[*].id"));
            cursor = JsonPath.read(page, "$.nextCursor");
        } while (cursor != null);

        assertThat(paged).containsExactlyElementsOf(all);
    }

    @Test
    void drillDownPagesThroughTheEntriesOfOneGroupOnly() throws Exception {
        String fingerprint = "a".repeat(64);
        String groupId = insertGroup(projectId, fingerprint, NOON);
        for (int i = 0; i < 5; i++) {
            insertEntry(projectId, fingerprint, NOON.minusSeconds(i / 2), "occurrence " + i);
        }
        insertEntry(projectId, "b".repeat(64), NOON, "other group");
        insertEntry(projectId, null, NOON, "not grouped");

        List<String> messages = new ArrayList<>();
        String cursor = null;
        do {
            String page = body(cursor == null ? logs(groupId, "limit", "2") : logs(groupId, "limit", "2", "cursor", cursor));
            messages.addAll(JsonPath.read(page, "$.items[*].message"));
            cursor = JsonPath.read(page, "$.nextCursor");
        } while (cursor != null);

        // Newest first; equal timestamps by id, newest id first.
        assertThat(messages).containsExactly("occurrence 1", "occurrence 0", "occurrence 3", "occurrence 2", "occurrence 4");
    }

    // --- Isolation and authentication ---

    @Test
    void userCannotSeeErrorGroupsOfAnotherUsersProject() throws Exception {
        String groupId = insertGroup(projectId, "a".repeat(64), NOON);
        insertEntry(projectId, "a".repeat(64), NOON, "secret");
        String bob = newUserToken();
        String bobProject = createProject(bob, "bob-app");

        // Alice's project: 404 as if it did not exist.
        for (MockHttpServletRequestBuilder request : List.of(
                get("/api/projects/{id}/error-groups", projectId),
                get("/api/projects/{id}/error-groups/{groupId}/logs", projectId, groupId))) {
            mvc.perform(withToken(request, bob))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("Project not found"));
        }
        // Alice's group through Bob's own project: the group is not in it.
        mvc.perform(withToken(get("/api/projects/{id}/error-groups/{groupId}/logs", bobProject, groupId), bob))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Error group not found"));
        mvc.perform(withToken(get("/api/projects/{id}/error-groups", bobProject), bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void groupOfAnotherProjectOfTheSameUserIsNotFound() throws Exception {
        String otherProject = createProject(token, "other");
        String groupId = insertGroup(otherProject, "a".repeat(64), NOON);

        logs(groupId).andExpect(status().isNotFound());
        mvc.perform(withToken(get("/api/projects/{id}/error-groups/{groupId}/logs", projectId, UUID.randomUUID()), token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Error group not found"));
    }

    @Test
    void missingTokenIs401() throws Exception {
        String groupId = insertGroup(projectId, "a".repeat(64), NOON);

        mvc.perform(get("/api/projects/{id}/error-groups", projectId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/projects/{id}/error-groups/{groupId}/logs", projectId, groupId))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void cursorsOfAnotherProjectNeverShowItsEntriesOrGroups() throws Exception {
        // The same fingerprint in both projects: only the project scope keeps the entries apart.
        String fingerprint = "a".repeat(64);
        String aliceGroup = insertGroup(projectId, fingerprint, NOON);
        for (int i = 0; i < 3; i++) {
            insertEntry(projectId, fingerprint, NOON.minusSeconds(i), "alice " + i);
        }
        String bob = newUserToken();
        String bobProject = createProject(bob, "bob-app");
        String bobGroup = insertGroup(bobProject, fingerprint, NOON);
        for (int i = 0; i < 3; i++) {
            insertEntry(bobProject, fingerprint, NOON.minusSeconds(i), "bob " + i);
        }

        String aliceEntriesCursor = JsonPath.read(body(logs(aliceGroup, "limit", "1")), "$.nextCursor");
        String bobPage = body(mvc.perform(withToken(
                get("/api/projects/{id}/error-groups/{groupId}/logs", bobProject, bobGroup)
                        .param("cursor", aliceEntriesCursor), bob)));
        assertThat(JsonPath.<List<String>>read(bobPage, "$.items[*].message")).containsExactly("bob 1", "bob 2");

        insertGroup(projectId, "b".repeat(64), NOON.minusSeconds(10));
        String aliceGroupsCursor = JsonPath.read(body(list("limit", "1")), "$.nextCursor");
        String bobGroups = body(mvc.perform(withToken(
                get("/api/projects/{id}/error-groups", bobProject).param("cursor", aliceGroupsCursor), bob)));
        assertThat(JsonPath.<List<Object>>read(bobGroups, "$.items")).isEmpty();
    }

    @Test
    void anotherUsersCursorDoesNotOpenAnotherUsersProject() throws Exception {
        insertGroup(projectId, "a".repeat(64), NOON);
        insertGroup(projectId, "b".repeat(64), NOON.minusSeconds(1));
        String cursor = JsonPath.read(body(list("limit", "1")), "$.nextCursor");
        String bob = newUserToken();

        mvc.perform(withToken(get("/api/projects/{id}/error-groups", projectId).param("cursor", cursor), bob))
                .andExpect(status().isNotFound());
    }

    @Test
    void messageWithNulCharactersIsGroupedLikeTheSameMessageWithout() throws Exception {
        String key = createApiKey(token, projectId);
        // NUL is stripped before the fingerprint is computed, so it can neither fail the batch nor split the group.
        mvc.perform(json(post("/api/ingest"), """
                        {"entries": [
                          {"level": "ERROR", "message": "Could not save order 1"},
                          {"level": "ERROR", "message": "Could not\\u0000 save order\\u0000 2"}
                        ]}
                        """).header("X-API-Key", key))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> rowCount() == 2);

        String groups = body(list());
        assertThat(JsonPath.<List<Integer>>read(groups, "$.items[*].occurrenceCount")).containsExactly(2);
        assertThat(JsonPath.<List<String>>read(groups, "$.items[*].title")).containsExactly("Could not save order <num>");
    }

    @Test
    void oversizedMessageAndStackTraceStillGroupByWhereTheErrorWasThrown() throws Exception {
        String key = createApiKey(token, projectId);
        String frames = "\\n\\tat com.shop.Discounts.apply(Discounts.java:21)\\n\\tat com.shop.Orders.place(Orders.java:50)";
        String hugeTail = "x".repeat(70_000);
        // The second trace is cut at the server's limit; the top frames survive, so the group is the same.
        mvc.perform(json(post("/api/ingest"), """
                        {"entries": [
                          {"level": "ERROR", "message": "failed", "exceptionClass": "java.lang.IllegalStateException",
                           "stackTrace": "java.lang.IllegalStateException%s"},
                          {"level": "ERROR", "message": "%s", "exceptionClass": "java.lang.IllegalStateException",
                           "stackTrace": "java.lang.IllegalStateException%s\\n%s"}
                        ]}
                        """.formatted(frames, "m".repeat(40_000), frames, hugeTail)).header("X-API-Key", key))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> rowCount() == 2);

        String groups = body(list());
        assertThat(JsonPath.<List<Integer>>read(groups, "$.items[*].occurrenceCount")).containsExactly(2);
        assertThat(JsonPath.<List<String>>read(groups, "$.items[*].title"))
                .containsExactly("IllegalStateException in Discounts.apply");
    }

    @Test
    void sameErrorInTwoProjectsOfOneUserIsTwoSeparateGroups() throws Exception {
        String otherProject = createProject(token, "other");
        String body = """
                {"entries": [{"level": "ERROR", "message": "Could not save order 7"}]}
                """;
        for (String project : List.of(projectId, otherProject)) {
            mvc.perform(json(post("/api/ingest"), body).header("X-API-Key", createApiKey(token, project)))
                    .andExpect(status().isAccepted());
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> rowCount() == 1
                && jdbc.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?::uuid", Long.class,
                otherProject) == 1);

        assertThat(JsonPath.<List<Integer>>read(body(list()), "$.items[*].occurrenceCount")).containsExactly(1);
        String otherGroups = body(mvc.perform(withToken(get("/api/projects/{id}/error-groups", otherProject), token)));
        assertThat(JsonPath.<List<Integer>>read(otherGroups, "$.items[*].occurrenceCount")).containsExactly(1);
    }

    // --- Invalid parameters ---

    @ParameterizedTest
    @CsvSource({"cursor, garbage", "limit, 0", "limit, 201", "limit, ten"})
    void invalidParameterIs400NamingTheField(String name, String value) throws Exception {
        String groupId = insertGroup(projectId, "a".repeat(64), NOON);

        for (ResultActions result : List.of(list(name, value), logs(groupId, name, value))) {
            result.andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.errors." + name).isNotEmpty());
        }
    }

    @Test
    void invalidGroupIdIs400() throws Exception {
        mvc.perform(withToken(get("/api/projects/{id}/error-groups/not-a-uuid/logs", projectId), token))
                .andExpect(status().isBadRequest());
    }

    // --- Helpers ---

    private ResultActions list(String... params) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/projects/{id}/error-groups", projectId);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return mvc.perform(withToken(request, token));
    }

    private ResultActions logs(String groupId, String... params) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/projects/{id}/error-groups/{groupId}/logs", projectId, groupId);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return mvc.perform(withToken(request, token));
    }

    private static String body(ResultActions result) throws Exception {
        return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private long rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?::uuid", Long.class, projectId);
    }

    private String insertGroup(String project, String fingerprint, Instant lastSeen) {
        return jdbc.queryForObject("""
                INSERT INTO error_groups (project_id, fingerprint, title, first_seen, last_seen, occurrence_count)
                VALUES (?::uuid, ?, 'title', ?, ?, 1) RETURNING id::text
                """, String.class, project, fingerprint, lastSeen.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                lastSeen.atOffset(ZoneOffset.UTC));
    }

    private void insertEntry(String project, String fingerprint, Instant timestamp, String message) {
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", level, message, fingerprint)
                VALUES (?::uuid, ?, 'ERROR', ?, ?)
                """, project, timestamp.atOffset(ZoneOffset.UTC), message, fingerprint);
    }
}
