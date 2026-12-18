package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.apikey.ApiKeyRepository;
import io.github.adicefo.tracewell.apikey.ApiKeys;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

/** Default limits from application.yml: 1 MB body, 500 entries, 32 KB message, 64 KB stack trace, 20 properties. */
class IngestApiTest extends ApiTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApiKeyRepository keys;

    @Test
    void validBatchIsAcceptedAndWrittenAfterFlush() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String key = createApiKey(token, projectId);

        ingest(key, """
                {"entries": [
                  {"timestamp": "2026-01-01T12:00:00Z", "level": "error", "service": " checkout ",
                   "logger": "com.example.CheckoutService", "message": "Payment failed",
                   "exceptionClass": "java.lang.IllegalStateException", "stackTrace": "at Checkout.pay(Checkout.java:42)",
                   "properties": {"orderId": "1234", "region": "eu"}},
                  {"level": "INFO", "message": "Started"}
                ]}
                """)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(2));

        List<Map<String, Object>> rows = awaitRows(projectId, 2);
        Map<String, Object> error = rows.stream().filter(row -> row.get("level").equals("ERROR")).findFirst().orElseThrow();
        assertThat(error.get("service")).isEqualTo("checkout");
        assertThat(error.get("logger")).isEqualTo("com.example.CheckoutService");
        assertThat(error.get("message")).isEqualTo("Payment failed");
        assertThat(error.get("exception_class")).isEqualTo("java.lang.IllegalStateException");
        assertThat(error.get("stack_trace")).isEqualTo("at Checkout.pay(Checkout.java:42)");
        assertThat(error.get("ts")).isEqualTo("2026-01-01T12:00:00Z");
        assertThat(error.get("order_id")).isEqualTo("1234");

        Map<String, Object> info = rows.stream().filter(row -> row.get("level").equals("INFO")).findFirst().orElseThrow();
        assertThat(info.get("service")).isNull();
        assertThat(info.get("props")).isEqualTo("{}");
        // No timestamp sent: the server's receive time is used.
        assertThat(Instant.parse((String) info.get("ts"))).isAfter(Instant.now().minus(Duration.ofMinutes(5)));
    }

    @Test
    void keyWritesOnlyToItsOwnProject() throws Exception {
        String alice = newUserToken();
        String aliceProject = createProject(alice, "alice-app");
        String aliceKey = createApiKey(alice, aliceProject);
        String bobProject = createProject(newUserToken(), "bob-app");

        // A projectId in the payload is ignored: the key alone decides the project.
        ingest(aliceKey, """
                {"projectId": "%s", "entries": [{"projectId": "%s", "level": "INFO", "message": "hello"}]}
                """.formatted(bobProject, bobProject))
                .andExpect(status().isAccepted());

        awaitRows(aliceProject, 1);
        assertThat(countRows(bobProject)).isZero();
    }

    @Test
    void missingKeyIs401() throws Exception {
        mvc.perform(json(post("/api/ingest"), oneEntry()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "ApiKey header=\"X-API-Key\""))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Missing or invalid API key"));
    }

    @Test
    void unknownKeyIs401() throws Exception {
        ingest(ApiKeys.generate().key(), oneEntry()).andExpect(status().isUnauthorized());
        ingest("not-a-key", oneEntry()).andExpect(status().isUnauthorized());
    }

    @Test
    void keyWithKnownPrefixButWrongSecretIs401() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));
        String tampered = key.substring(0, key.length() - 1) + (key.endsWith("A") ? "B" : "A");

        ingest(tampered, oneEntry()).andExpect(status().isUnauthorized());
    }

    @Test
    void revokedKeyIs401() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String created = createKey(token, projectId, "ci");
        String key = JsonPath.read(created, "$.key");
        String keyId = JsonPath.read(created, "$.id");
        ingest(key, oneEntry()).andExpect(status().isAccepted());

        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectId, keyId), token))
                .andExpect(status().isNoContent());

        ingest(key, oneEntry()).andExpect(status().isUnauthorized());
    }

    @Test
    void loginTokenIsNotAcceptedForIngestion() throws Exception {
        String token = newUserToken();
        createProject(token, "app");

        mvc.perform(withToken(json(post("/api/ingest"), oneEntry()), token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void successfulIngestUpdatesLastUsedAt() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String created = createKey(token, projectId, "ci");
        UUID keyId = UUID.fromString(JsonPath.read(created, "$.id"));
        assertThat(keys.findById(keyId).orElseThrow().getLastUsedAt()).isNull();

        ingest(JsonPath.read(created, "$.key"), oneEntry()).andExpect(status().isAccepted());

        assertThat(keys.findById(keyId).orElseThrow().getLastUsedAt()).isNotNull();
    }

    @Test
    void longFieldsAreTruncatedAndNulCharactersRemoved() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String key = createApiKey(token, projectId);

        ingest(key, """
                {"entries": [{"level": "WARN", "message": "%s", "stackTrace": "%s",
                              "properties": {"user\\u0000": "a\\u0000b"}},
                             {"level": "INFO", "message": "nul\\u0000inside"}]}
                """.formatted("m".repeat(40_000), "s".repeat(70_000)))
                .andExpect(status().isAccepted());

        List<Map<String, Object>> rows = awaitRows(projectId, 2);
        Map<String, Object> warn = rows.stream().filter(row -> row.get("level").equals("WARN")).findFirst().orElseThrow();
        assertThat((String) warn.get("message")).hasSize(32_768);
        assertThat((String) warn.get("stack_trace")).hasSize(65_536);
        assertThat(warn.get("props")).isEqualTo("{\"user\": \"ab\"}");
        Map<String, Object> info = rows.stream().filter(row -> row.get("level").equals("INFO")).findFirst().orElseThrow();
        assertThat(info.get("message")).isEqualTo("nulinside");
    }

    @Test
    void bodyOverOneMegabyteIs413() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));

        ingest(key, """
                {"entries": [{"level": "INFO", "message": "%s"}]}
                """.formatted("x".repeat(1024 * 1024)))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void moreThanMaxBatchSizeIs400() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String key = createApiKey(token, projectId);
        String entries = IntStream.range(0, 501)
                .mapToObj(i -> "{\"level\": \"INFO\", \"message\": \"m" + i + "\"}")
                .collect(Collectors.joining(","));

        ingest(key, "{\"entries\": [" + entries + "]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.entries").value("at most 500 entries per batch"));
        assertThat(countRows(projectId)).isZero();
    }

    @Test
    void invalidEntriesAre400WithFieldErrors() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String key = createApiKey(token, projectId);

        ingest(key, """
                {"entries": [
                  {"level": "INFO", "message": "fine"},
                  {"level": "WARNING", "message": "bad level"},
                  {"level": "INFO"}
                ]}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors['entries[1].level']").value(
                        "must be one of TRACE, DEBUG, INFO, WARN, ERROR, FATAL"))
                .andExpect(jsonPath("$.errors['entries[2].message']").isNotEmpty());
        // All or nothing: the valid entry was not written either.
        assertThat(countRows(projectId)).isZero();
    }

    @Test
    void tooManyPropertiesIs400() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));
        String properties = IntStream.range(0, 21)
                .mapToObj(i -> "\"k" + i + "\": \"v\"")
                .collect(Collectors.joining(","));

        ingest(key, "{\"entries\": [{\"level\": \"INFO\", \"message\": \"m\", \"properties\": {" + properties + "}}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['entries[0].properties']").value("at most 20 properties"));
    }

    @Test
    void emptyOrMalformedBodyIs400() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));

        ingest(key, "{\"entries\": []}").andExpect(status().isBadRequest());
        ingest(key, "{}").andExpect(status().isBadRequest());
        ingest(key, "{\"entries\": [").andExpect(status().isBadRequest());
        ingest(key, "{\"entries\": [{\"level\": \"INFO\", \"message\": \"m\", \"timestamp\": \"yesterday\"}]}")
                .andExpect(status().isBadRequest());
    }

    private ResultActions ingest(String apiKey, String body) throws Exception {
        return mvc.perform(json(post("/api/ingest"), body).header("X-API-Key", apiKey));
    }

    private static String oneEntry() {
        return """
                {"entries": [{"level": "INFO", "message": "hello"}]}
                """;
    }

    private int countRows(String projectId) {
        return jdbc.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?::uuid", Integer.class,
                projectId);
    }

    /** Waits for the background writer to flush (every second by default). */
    private List<Map<String, Object>> awaitRows(String projectId, int expected) {
        await().atMost(Duration.ofSeconds(10)).until(() -> countRows(projectId) == expected);
        return jdbc.queryForList("""
                SELECT level, service, logger, message, exception_class, stack_trace, properties::text AS props,
                       properties ->> 'orderId' AS order_id,
                       to_char("timestamp" AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') AS ts
                FROM log_entries WHERE project_id = ?::uuid
                """, projectId);
    }
}
