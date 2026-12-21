package io.github.adicefo.tracewell.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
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

/** Rows are inserted directly, so each test controls exact timestamps; one test goes through ingestion. */
class LogQueryApiTest extends ApiTestSupport {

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
    void ingestedEntryCanBeQueriedWithAllItsFields() throws Exception {
        String key = createApiKey(token, projectId);
        mvc.perform(json(post("/api/ingest"), """
                        {"entries": [
                          {"timestamp": "2026-01-01T12:00:00.123456Z", "level": "error", "service": "checkout",
                           "logger": "com.example.Checkout", "message": "Payment failed",
                           "exceptionClass": "java.lang.IllegalStateException", "stackTrace": "at Checkout.pay",
                           "properties": {"orderId": "1234"}}
                        ]}
                        """).header("X-API-Key", key))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> !messages().isEmpty());

        query("level", "ERROR", "service", "checkout", "q", "payment", "prop", "orderId=1234")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").isNumber())
                .andExpect(jsonPath("$.items[0].timestamp").value("2026-01-01T12:00:00.123456Z"))
                .andExpect(jsonPath("$.items[0].receivedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].level").value("ERROR"))
                .andExpect(jsonPath("$.items[0].service").value("checkout"))
                .andExpect(jsonPath("$.items[0].logger").value("com.example.Checkout"))
                .andExpect(jsonPath("$.items[0].message").value("Payment failed"))
                .andExpect(jsonPath("$.items[0].exceptionClass").value("java.lang.IllegalStateException"))
                .andExpect(jsonPath("$.items[0].stackTrace").value("at Checkout.pay"))
                .andExpect(jsonPath("$.items[0].properties.orderId").value("1234"))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    @Test
    void projectWithoutLogsReturnsAnEmptyPage() throws Exception {
        query().andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    // --- Filters ---

    @Test
    void returnsNewestFirstByEventTime() throws Exception {
        insert(NOON, "middle");
        insert(NOON.minusSeconds(1), "oldest");
        insert(NOON.plusSeconds(1), "newest");

        assertThat(messages()).containsExactly("newest", "middle", "oldest");
    }

    @Test
    void timeRangeIncludesFromAndExcludesTo() throws Exception {
        insert(NOON.minusSeconds(1), "before");
        insert(NOON, "at from");
        insert(NOON.plusSeconds(30), "inside");
        insert(NOON.plusSeconds(60), "at to");

        String to = NOON.plusSeconds(60).toString();
        assertThat(messages("from", NOON.toString(), "to", to)).containsExactly("inside", "at from");
        assertThat(messages("from", NOON.toString())).containsExactly("at to", "inside", "at from");
        assertThat(messages("to", to)).containsExactly("inside", "at from", "before");
        // Offsets other than Z are fine too.
        assertThat(messages("from", "2026-01-01T13:00:00+01:00", "to", to)).containsExactly("inside", "at from");
    }

    @Test
    void levelFilterTakesOneOrMoreLevelsInAnyCase() throws Exception {
        insert(NOON, "INFO", null, "info", "{}");
        insert(NOON.minusSeconds(1), "ERROR", null, "error", "{}");
        insert(NOON.minusSeconds(2), "FATAL", null, "fatal", "{}");

        assertThat(messages("level", "ERROR")).containsExactly("error");
        assertThat(messages("level", "error, Fatal")).containsExactly("error", "fatal");
        assertThat(messages("level", "ERROR", "level", "INFO")).containsExactly("info", "error");
        assertThat(messages("level", "DEBUG")).isEmpty();
    }

    @Test
    void serviceFilterIsAnExactMatch() throws Exception {
        insert(NOON, "INFO", "checkout", "checkout", "{}");
        insert(NOON, "INFO", "checkout-worker", "worker", "{}");
        insert(NOON, "INFO", null, "none", "{}");

        assertThat(messages("service", "checkout")).containsExactly("checkout");
        assertThat(messages("service", "check%")).isEmpty();
    }

    @Test
    void textSearchMatchesWordsPhrasesAndExclusions() throws Exception {
        insert(NOON, "Payment failed for order 42");
        insert(NOON.minusSeconds(1), "Payment accepted");
        insert(NOON.minusSeconds(2), "failed to load payment page");

        assertThat(messages("q", "payment FAILED"))
                .containsExactly("Payment failed for order 42", "failed to load payment page");
        assertThat(messages("q", "\"payment failed\"")).containsExactly("Payment failed for order 42");
        assertThat(messages("q", "payment -failed")).containsExactly("Payment accepted");
        assertThat(messages("q", "refund")).isEmpty();
    }

    @Test
    void textSearchAcceptsAnyInputWithoutErrors() throws Exception {
        insert(NOON, "hello");

        for (String q : List.of("'; DROP TABLE log_entries; --", "a & | ! (", "\"unclosed", "%", "\\", "🙂")) {
            query("q", q).andExpect(status().isOk());
        }
        assertThat(messages()).containsExactly("hello");
    }

    @Test
    void propertyFilterMatchesKeyAndValueExactly() throws Exception {
        insert(NOON, "INFO", null, "match", """
                {"orderId": "42", "region": "eu"}""");
        insert(NOON, "INFO", null, "other value", """
                {"orderId": "421"}""");
        insert(NOON, "INFO", null, "other key", """
                {"userId": "42"}""");
        insert(NOON, "INFO", null, "equals sign", """
                {"query": "a=\\"b\\""}""");

        assertThat(messages("prop", "orderId=42")).containsExactly("match");
        assertThat(messages("prop", "query=a=\"b\"")).containsExactly("equals sign");
        assertThat(messages("prop", "orderId=")).isEmpty();
    }

    @Test
    void combinedFiltersMustAllMatch() throws Exception {
        String props = "{\"orderId\": \"42\"}";
        insert(NOON, "ERROR", "checkout", "payment failed", props);
        insert(NOON.minusSeconds(3600), "ERROR", "checkout", "payment failed too early", props);
        insert(NOON, "WARN", "checkout", "payment failed wrong level", props);
        insert(NOON, "ERROR", "billing", "payment failed wrong service", props);
        insert(NOON, "ERROR", "checkout", "wrong text", props);
        insert(NOON, "ERROR", "checkout", "payment failed wrong property", "{}");

        assertThat(messages("from", NOON.minusSeconds(60).toString(), "to", NOON.plusSeconds(60).toString(),
                "level", "ERROR", "service", "checkout", "q", "payment", "prop", "orderId=42"))
                .containsExactly("payment failed");
    }

    @Test
    void blankParametersAreIgnored() throws Exception {
        insert(NOON, "hello");

        assertThat(messages("from", "", "to", "", "level", "", "service", " ", "q", "", "prop", "", "cursor", "",
                "limit", "")).containsExactly("hello");
    }

    // --- Pagination ---

    @Test
    void pagesHaveNoDuplicatesOrGapsEvenWithEqualTimestamps() throws Exception {
        // 3 entries per timestamp and pages of 4: page borders fall inside groups of equal timestamps.
        for (int i = 0; i < 21; i++) {
            insert(NOON.minusSeconds(i / 3), "entry " + i);
        }
        List<String> all = messages();
        assertThat(all).hasSize(21).doesNotHaveDuplicates();

        assertThat(messagesOfAllPages(4)).containsExactlyElementsOf(all);
    }

    @Test
    void entriesArrivingBetweenPagesDoNotShiftTheNextPage() throws Exception {
        for (int i = 0; i < 4; i++) {
            insert(NOON.minusSeconds(i), "entry " + i);
        }
        String firstPage = body(query("limit", "2"));
        assertThat(JsonPath.<List<String>>read(firstPage, "$.items[*].message")).containsExactly("entry 0", "entry 1");

        insert(NOON.plusSeconds(1), "new");

        assertThat(messages("limit", "2", "cursor", JsonPath.read(firstPage, "$.nextCursor")))
                .containsExactly("entry 2", "entry 3");
    }

    @Test
    void filtersApplyToEveryPage() throws Exception {
        for (int i = 0; i < 10; i++) {
            insert(NOON.minusSeconds(i), i % 2 == 0 ? "ERROR" : "INFO", null, "entry " + i, "{}");
        }

        assertThat(messagesOfAllPages(2, "level", "ERROR"))
                .containsExactly("entry 0", "entry 2", "entry 4", "entry 6", "entry 8");
    }

    @Test
    void fullLastPageHasNoNextCursor() throws Exception {
        insert(NOON, "a");
        insert(NOON, "b");

        query("limit", "2").andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
        query("limit", "1").andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
    }

    @Test
    void limitDefaultsTo50AndGoesUpTo200() throws Exception {
        for (int i = 0; i < 201; i++) {
            insert(NOON, "entry " + i);
        }

        query().andExpect(jsonPath("$.items.length()").value(49));
        query("limit", "200").andExpect(jsonPath("$.items.length()").value(200));
    }

    // --- Isolation and authentication ---

    @Test
    void userCannotReadLogsOfAnotherUsersProject() throws Exception {
        insert(NOON, "secret");
        String bob = newUserToken();

        // Same answer as for a project that does not exist.
        for (String id : List.of(projectId, UUID.randomUUID().toString())) {
            mvc.perform(withToken(get("/api/projects/{id}/logs", id), bob))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("Project not found"));
        }
    }

    @Test
    void ownProjectNeverShowsEntriesOfOtherProjects() throws Exception {
        insert(NOON, "ERROR", "checkout", "secret", "{\"orderId\": \"42\"}");
        insert(NOON.minusSeconds(1), "secret too");
        String foreignCursor = JsonPath.read(body(query("limit", "1")), "$.nextCursor");
        String bob = newUserToken();
        String bobProject = createProject(bob, "bob-app");

        for (String[] params : new String[][] {
                {}, {"level", "ERROR"}, {"service", "checkout"}, {"q", "secret"}, {"prop", "orderId=42"},
                {"cursor", foreignCursor}}) {
            mvc.perform(withToken(logsRequest(bobProject, params), bob))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(0));
        }
    }

    @Test
    void missingTokenOrApiKeyInsteadOfTokenIs401() throws Exception {
        String key = createApiKey(token, projectId);

        mvc.perform(logsRequest(projectId)).andExpect(status().isUnauthorized());
        mvc.perform(logsRequest(projectId).header("X-API-Key", key)).andExpect(status().isUnauthorized());
        mvc.perform(withToken(logsRequest(projectId), key)).andExpect(status().isUnauthorized());
    }

    // --- Invalid parameters ---

    @ParameterizedTest
    @CsvSource({
            "from, yesterday",
            "to, 2026-01-01",
            "from, +1000000000-01-01T00:00:00Z",
            "level, WARNING",
            "level, 'ERROR,nope'",
            "prop, orderId",
            "prop, =42",
            "cursor, garbage",
            "limit, 0",
            "limit, 201",
            "limit, ten"
    })
    void invalidParameterIs400NamingTheField(String name, String value) throws Exception {
        expectInvalid(name, query(name, value));
    }

    @Test
    void emptyOrReversedTimeRangeIs400() throws Exception {
        expectInvalid("to", query("from", NOON.toString(), "to", NOON.toString()));
        expectInvalid("to", query("from", NOON.toString(), "to", NOON.minusSeconds(1).toString()));
    }

    @Test
    void nulCharactersAndOverlongValuesAre400() throws Exception {
        for (String name : List.of("service", "q", "prop")) {
            expectInvalid(name, query(name, "a=\0"));
            expectInvalid(name, query(name, "a=" + "x".repeat(1200)));
        }
    }

    private static void expectInvalid(String field, ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors." + field).isNotEmpty())
                // Spring's own type mismatch messages contain class names.
                .andExpect(content().string(not(containsString("java."))));
    }

    private ResultActions query(String... params) throws Exception {
        return mvc.perform(withToken(logsRequest(projectId, params), token));
    }

    private static MockHttpServletRequestBuilder logsRequest(String projectId, String... params) {
        MockHttpServletRequestBuilder request = get("/api/projects/{id}/logs", projectId);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return request;
    }

    private static String body(ResultActions result) throws Exception {
        return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private List<String> messages(String... params) throws Exception {
        return JsonPath.read(body(query(params)), "$.items[*].message");
    }

    private List<String> messagesOfAllPages(int limit, String... filters) throws Exception {
        List<String> messages = new ArrayList<>();
        String cursor = "";
        while (cursor != null) {
            List<String> params = new ArrayList<>(List.of(filters));
            params.addAll(List.of("limit", String.valueOf(limit), "cursor", cursor));
            String page = body(query(params.toArray(String[]::new)));
            List<String> items = JsonPath.read(page, "$.items[*].message");
            assertThat(items).isNotEmpty().hasSizeLessThanOrEqualTo(limit);
            messages.addAll(items);
            cursor = JsonPath.read(page, "$.nextCursor");
        }
        return messages;
    }

    private void insert(Instant timestamp, String message) {
        insert(timestamp, "INFO", null, message, "{}");
    }

    private void insert(Instant timestamp, String level, String service, String message, String properties) {
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", level, service, message, properties)
                VALUES (?::uuid, ?, ?, ?, ?, ?::jsonb)
                """, projectId, timestamp.atOffset(ZoneOffset.UTC), level, service, message, properties);
    }
}
