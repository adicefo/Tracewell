package io.github.adicefo.tracewell.livetail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.livetail.SseTestClient.Event;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * {@code GET /api/projects/{id}/logs/stream} over a real HTTP connection. Entries are sent through
 * {@code POST /api/ingest}, so they take the real path: queue, batch writer, commit, live tail.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LiveTailApiTest extends ApiTestSupport {

    // The batch writer flushes within a second (default flush interval).
    private static final Duration EVENT_TIMEOUT = Duration.ofSeconds(10);

    @LocalServerPort
    int port;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    void newEntriesOfTheProjectAreStreamedAsTheyAreWritten() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, ""), token)) {
            assertThat(stream.response().statusCode()).isEqualTo(200);
            assertThat(stream.response().headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("text/event-stream"));
            ingest(key, """
                    {"level": "INFO", "message": "Order placed", "service": "shop", "properties": {"orderId": "7"}},
                    {"level": "ERROR", "message": "Payment failed", "exceptionClass": "java.lang.IllegalStateException",
                     "stackTrace": "java.lang.IllegalStateException\\n\\tat com.shop.Pay.charge(Pay.java:1)"}
                    """);

            Event first = nextLog(stream);
            Event second = nextLog(stream);
            assertThat(JsonPath.<String>read(first.data(), "$.message")).isEqualTo("Order placed");
            assertThat(JsonPath.<String>read(first.data(), "$.service")).isEqualTo("shop");
            assertThat(JsonPath.<Map<String, String>>read(first.data(), "$.properties")).isEqualTo(Map.of("orderId", "7"));
            assertThat(JsonPath.<String>read(second.data(), "$.exceptionClass"))
                    .isEqualTo("java.lang.IllegalStateException");

            // Same entries, same ids and fields as the explorer returns (newest first there).
            String logs = logs(token, projectId);
            assertThat(first.id()).isEqualTo(JsonPath.read(logs, "$.items[1].id").toString());
            assertThat(JsonPath.<Object>read(second.data(), "$"))
                    .isEqualTo(JsonPath.read(logs, "$.items[0]"));
        }
    }

    @Test
    void levelFilterStreamsOnlyTheChosenLevels() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, "?level=error,fatal"), token)) {
            ingest(key, """
                    {"level": "INFO", "message": "fine"},
                    {"level": "WARN", "message": "hmm"},
                    {"level": "ERROR", "message": "broken"},
                    {"level": "fatal", "message": "down"}
                    """);

            // One batch, published in order: had INFO or WARN been sent, they would come first.
            assertThat(JsonPath.<String>read(nextLog(stream).data(), "$.message")).isEqualTo("broken");
            assertThat(JsonPath.<String>read(nextLog(stream).data(), "$.message")).isEqualTo("down");
        }
    }

    @Test
    void anotherProjectsEntriesNeverAppear() throws Exception {
        String token = newUserToken();
        String watched = createProject(token, "watched");
        String other = createProject(token, "other");
        String otherUser = newUserToken();
        String otherUsersProject = createProject(otherUser, "theirs");

        try (SseTestClient stream = SseTestClient.open(streamUrl(watched, ""), token)) {
            ingest(createApiKey(token, other), "{\"level\": \"INFO\", \"message\": \"other project\"}");
            ingest(createApiKey(otherUser, otherUsersProject), "{\"level\": \"INFO\", \"message\": \"other user\"}");
            ingest(createApiKey(token, watched), "{\"level\": \"INFO\", \"message\": \"mine\"}");

            assertThat(JsonPath.<String>read(nextLog(stream).data(), "$.message")).isEqualTo("mine");
            assertThat(stream.poll(Duration.ofMillis(1500))).isNull();
        }
    }

    @Test
    void anotherUsersProjectIsNotFound() throws Exception {
        String owner = newUserToken();
        String projectId = createProject(owner, "private");
        String intruder = newUserToken();

        HttpResponse<String> response = SseTestClient.get(streamUrl(projectId, ""), intruder);

        assertThat(response.statusCode()).isEqualTo(404);
        // A client that accepts only text/event-stream still gets the error as problem details.
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(JsonPath.<String>read(response.body(), "$.detail")).isEqualTo("Project not found");
    }

    @Test
    void unknownProjectIsNotFound() throws Exception {
        HttpResponse<String> response = SseTestClient.get(
                streamUrl("0190f0c0-0000-7000-8000-000000000000", ""), newUserToken());

        assertThat(response.statusCode()).isEqualTo(404);
    }

    @Test
    void missingOrInvalidTokenIsUnauthorized() throws Exception {
        String projectId = createProject(newUserToken(), "shop");

        assertThat(SseTestClient.get(streamUrl(projectId, ""), null).statusCode()).isEqualTo(401);
        assertThat(SseTestClient.get(streamUrl(projectId, ""), "not-a-jwt").statusCode()).isEqualTo(401);
    }

    @Test
    void apiKeyCannotOpenAStream() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");

        mvc.perform(get("/api/projects/{id}/logs/stream", projectId).header("X-API-Key", createApiKey(token, projectId)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidLevelIsBadRequest() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");

        HttpResponse<String> response = SseTestClient.get(streamUrl(projectId, "?level=ERROR,LOUD"), token);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JsonPath.<String>read(response.body(), "$.errors.level")).startsWith("must be one or more of");
    }

    @Test
    void tooManyStreamsOfOneUserAreRefused() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        List<SseTestClient> open = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                open.add(SseTestClient.open(streamUrl(projectId, ""), token));
            }

            HttpResponse<String> refused = SseTestClient.get(streamUrl(projectId, ""), token);

            assertThat(refused.statusCode()).isEqualTo(429);
            assertThat(refused.headers().firstValue("Retry-After")).isPresent();
            // The limit is per user: someone else can still open one.
            String otherUser = newUserToken();
            try (SseTestClient other = SseTestClient.open(streamUrl(createProject(otherUser, "x"), ""), otherUser)) {
                assertThat(other.response().statusCode()).isEqualTo(200);
            }
        } finally {
            open.forEach(SseTestClient::close);
        }
    }

    @Test
    void streamEndsWhenItsTokenExpires() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        // The decoder allows 60 s of clock skew, so a token that expires in two seconds is still accepted.
        String shortLived = tokenFor(jwtDecoder.decode(token).getSubject(), Instant.now().plusSeconds(2));

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId, ""), shortLived)) {
            assertThat(stream.response().statusCode()).isEqualTo(200);
            assertThat(stream.next(EVENT_TIMEOUT)).isSameAs(SseTestClient.END);
        }
    }

    private String tokenFor(String userId, Instant expiresAt) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("tracewell")
                .subject(userId)
                .issuedAt(now)
                .expiresAt(expiresAt)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static Event nextLog(SseTestClient stream) throws InterruptedException {
        Event event = stream.next(EVENT_TIMEOUT);
        assertThat(event.name()).isEqualTo("log");
        return event;
    }

    private String streamUrl(String projectId, String query) {
        return "http://localhost:" + port + "/api/projects/" + projectId + "/logs/stream" + query;
    }

    private void ingest(String key, String entries) throws Exception {
        mvc.perform(json(post("/api/ingest"), "{\"entries\": [" + entries + "]}").header("X-API-Key", key))
                .andExpect(status().isAccepted());
    }

    private String logs(String token, String projectId) throws Exception {
        return mvc.perform(withToken(get("/api/projects/{id}/logs", projectId), token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
