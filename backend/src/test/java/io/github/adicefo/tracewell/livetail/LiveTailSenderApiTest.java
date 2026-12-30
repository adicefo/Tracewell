package io.github.adicefo.tracewell.livetail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.livetail.SseTestClient.Event;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * What the sender thread puts on the wire when things go wrong: overflow, silence, a vanished client.
 * Needs a short heartbeat and a tiny buffer, hence a context of its own.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "tracewell.livetail.heartbeat=300ms",
        "tracewell.livetail.buffer-size=2",
        "tracewell.livetail.max-streams-per-user=2"
})
class LiveTailSenderApiTest extends ApiTestSupport {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @LocalServerPort
    int port;

    @Test
    void anIdleStreamSendsKeepaliveCommentsAfterTheConnectedComment() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");

        try (RawStream stream = RawStream.open(streamUrl(projectId), token)) {
            assertThat(stream.nextNonBlank()).isEqualTo(":connected");
            assertThat(stream.nextNonBlank()).isEqualTo(":keepalive");
            assertThat(stream.nextNonBlank()).isEqualTo(":keepalive");
        }
    }

    @Test
    void entriesThatDoNotFitIntoTheBufferAreReportedAsDroppedAndNothingIsUnaccountedFor() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        String key = createApiKey(token, projectId);
        int total = 300;
        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < total; i++) {
            entries.append(i == 0 ? "" : ",").append("{\"level\": \"INFO\", \"message\": \"entry ").append(i).append("\"}");
        }

        try (SseTestClient stream = SseTestClient.open(streamUrl(projectId), token)) {
            // One batch is published in one tight loop, much faster than the sender can write: with room for two
            // entries, most of it cannot be buffered.
            mvc.perform(json(post("/api/ingest"), "{\"entries\": [" + entries + "]}").header("X-API-Key", key))
                    .andExpect(status().isAccepted());

            long logs = 0;
            long dropped = 0;
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (logs + dropped < total && System.nanoTime() < deadline) {
                Event event = stream.poll(Duration.ofMillis(500));
                if (event == null) {
                    continue;
                }
                if (event.name().equals("log")) {
                    logs++;
                } else if (event.name().equals("dropped")) {
                    dropped += JsonPath.<Number>read(event.data(), "$.count").longValue();
                }
            }

            assertThat(dropped).isPositive();
            assertThat(logs).isPositive();
            assertThat(logs + dropped).isEqualTo(total);
        }
    }

    @Test
    void aClientThatDisconnectsFreesItsSlot() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "shop");
        SseTestClient first = SseTestClient.open(streamUrl(projectId), token);
        SseTestClient second = SseTestClient.open(streamUrl(projectId), token);
        try {
            assertThat(statusOf(streamUrl(projectId), token)).isEqualTo(429);

            first.close();

            // The server notices the closed connection at the next write (a keepalive, every 300 ms).
            await().atMost(TIMEOUT).pollInterval(Duration.ofMillis(200))
                    .untilAsserted(() -> assertThat(statusOf(streamUrl(projectId), token)).isEqualTo(200));
        } finally {
            first.close();
            second.close();
        }
    }

    /** Status only; a stream that is accepted is closed again at once. */
    private static int statusOf(String url, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "text/event-stream")
                .build();
        HttpResponse<Stream<String>> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofLines());
        response.body().close();
        return response.statusCode();
    }

    private String streamUrl(String projectId) {
        return "http://localhost:" + port + "/api/projects/" + projectId + "/logs/stream";
    }

    /** The raw lines of a stream, comments included (SseTestClient skips those). */
    private static final class RawStream implements AutoCloseable {

        private final HttpResponse<Stream<String>> response;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();

        private RawStream(HttpResponse<Stream<String>> response) {
            this.response = response;
            Thread.ofVirtual().start(() -> {
                try (Stream<String> body = response.body()) {
                    body.forEach(lines::add);
                } catch (RuntimeException e) {
                    // Closed by the test.
                }
            });
        }

        static RawStream open(String url, String token) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "text/event-stream")
                    .build();
            return new RawStream(CLIENT.send(request, HttpResponse.BodyHandlers.ofLines()));
        }

        String nextNonBlank() throws InterruptedException {
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                String line = lines.poll(200, TimeUnit.MILLISECONDS);
                if (line != null && !line.isEmpty()) {
                    return line;
                }
            }
            throw new AssertionError("No line within " + TIMEOUT);
        }

        @Override
        public void close() {
            response.body().close();
        }
    }
}
