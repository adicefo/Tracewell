package io.github.adicefo.tracewell.livetail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.livetail.SseTestClient.Event;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Content that could break the SSE framing, and the ways a client can spell the level filter. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LiveTailCornerCaseApiTest extends ApiTestSupport {

    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(10);

    @LocalServerPort
    int port;

    @Test
    void contentThatLooksLikeSseFramingArrivesIntactOnOneDataLine() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);
        // A blank line, "event:" and "data:" inside the message would end the event or inject one if the data
        // were not JSON-escaped onto a single line.   is a line break to some parsers but not to SSE.
        String message = "line1\nline2\r\n\nevent: dropped\ndata: {\"count\": 99}\n\n"
                + "\"quoted\" \\ back\\slash café 😀 <script>alert(1)</script> &amp;   end";
        String stackTrace = "java.lang.IllegalStateException: boom\n\tat com.shop.Pay.charge(Pay.java:1)\r\n"
                + "Caused by: java.io.IOException: \"disk\"\n\n";

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, ""), token)) {
            ingest(key, """
                    {"level": "ERROR",
                     "message": "line1\\nline2\\r\\n\\nevent: dropped\\ndata: {\\"count\\": 99}\\n\\n\\"quoted\\" \\\\ back\\\\slash caf\\u00e9 \\ud83d\\ude00 <script>alert(1)</script> &amp; \\u2028 end",
                     "exceptionClass": "java.lang.IllegalStateException",
                     "stackTrace": "java.lang.IllegalStateException: boom\\n\\tat com.shop.Pay.charge(Pay.java:1)\\r\\nCaused by: java.io.IOException: \\"disk\\"\\n\\n",
                     "properties": {"note": "a\\nb \\"q\\" \\ud83d\\ude00", "<b>key</b>": "<i>v</i>"}}
                    """);

            Event event = stream.next(EVENT_TIMEOUT);

            assertThat(event.name()).isEqualTo("log");
            assertThat(event.data()).doesNotContain("\n").doesNotContain("\r");
            assertThat(JsonPath.<String>read(event.data(), "$.message")).isEqualTo(message);
            assertThat(JsonPath.<String>read(event.data(), "$.stackTrace")).isEqualTo(stackTrace);
            assertThat(JsonPath.<Map<String, String>>read(event.data(), "$.properties")).isEqualTo(
                    Map.of("note", "a\nb \"q\" 😀", "<b>key</b>", "<i>v</i>"));
            // The injected "dropped" event inside the message must not have become a real one.
            assertThat(stream.poll(Duration.ofMillis(500))).isNull();
        }
    }

    @Test
    void repeatedLevelParametersAreCombined() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, "?level=ERROR&level=WARN"), token)) {
            ingestLevels(key, "INFO", "WARN", "DEBUG", "ERROR");

            assertThat(nextMessage(stream)).isEqualTo("WARN");
            assertThat(nextMessage(stream)).isEqualTo("ERROR");
            assertThat(stream.poll(Duration.ofMillis(500))).isNull();
        }
    }

    @Test
    void blankLevelMeansAllLevels() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, "?level="), token)) {
            assertThat(stream.response().statusCode()).isEqualTo(200);
            ingestLevels(key, "TRACE", "INFO", "FATAL");

            assertThat(nextMessage(stream)).isEqualTo("TRACE");
            assertThat(nextMessage(stream)).isEqualTo("INFO");
            assertThat(nextMessage(stream)).isEqualTo("FATAL");
        }
    }

    @Test
    void levelNamesAreCaseInsensitiveAndMayBePadded() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, "?level=eRrOr,%20Warn"), token)) {
            ingestLevels(key, "INFO", "ERROR", "WARN");

            assertThat(nextMessage(stream)).isEqualTo("ERROR");
            assertThat(nextMessage(stream)).isEqualTo("WARN");
        }
    }

    @Test
    void aProjectIdThatIsNotAUuidIsABadRequestWithProblemDetails() throws Exception {
        HttpResponse<String> response = SseTestClient.get(streamUrl("not-a-uuid", ""), newUserToken());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    }

    private static String nextMessage(SseTestClient stream) throws InterruptedException {
        Event event = stream.next(EVENT_TIMEOUT);
        assertThat(event.name()).isEqualTo("log");
        return JsonPath.read(event.data(), "$.message");
    }

    /** One batch, one entry per level, each with its level as the message. */
    private void ingestLevels(String key, String... levels) throws Exception {
        StringBuilder entries = new StringBuilder();
        for (String level : levels) {
            entries.append(entries.isEmpty() ? "" : ",")
                    .append("{\"level\": \"").append(level).append("\", \"message\": \"").append(level).append("\"}");
        }
        ingest(key, entries.toString());
    }

    private void ingest(String key, String entries) throws Exception {
        mvc.perform(json(post("/api/ingest"), "{\"entries\": [" + entries + "]}").header("X-API-Key", key))
                .andExpect(status().isAccepted());
    }

    private String streamUrl(String projectId, String query) {
        return "http://localhost:" + port + "/api/projects/" + projectId + "/logs/stream" + query;
    }
}
