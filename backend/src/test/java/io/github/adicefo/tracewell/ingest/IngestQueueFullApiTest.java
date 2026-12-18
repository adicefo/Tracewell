package io.github.adicefo.tracewell.ingest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.adicefo.tracewell.ApiTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/**
 * A tiny queue and a writer that never flushes during the test (1h interval, huge flush size), so the
 * queue stays full: the 429 is deterministic instead of a race against the writer.
 * Separate class because it needs its own application context with these settings.
 */
@TestPropertySource(properties = {
        "tracewell.ingest.queue-capacity=5",
        "tracewell.ingest.max-batch-size=5",
        "tracewell.ingest.flush-size=1000",
        "tracewell.ingest.flush-interval=1h"
})
class IngestQueueFullApiTest extends ApiTestSupport {

    @Test
    void fullQueueIs429WithRetryAfter() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));

        ingest(key, 3).andExpect(status().isAccepted());
        // 3 of 5 places taken: a batch of 3 does not fit and is rejected whole, not split.
        ingest(key, 3)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Ingestion queue is full, retry later"));
        // The remaining 2 places are still free.
        ingest(key, 2).andExpect(status().isAccepted());
        ingest(key, 1).andExpect(status().isTooManyRequests());
    }

    private ResultActions ingest(String apiKey, int entries) throws Exception {
        String batch = "{\"level\": \"INFO\", \"message\": \"m\"},".repeat(entries);
        String body = "{\"entries\": [" + batch.substring(0, batch.length() - 1) + "]}";
        return mvc.perform(json(post("/api/ingest"), body).header("X-API-Key", apiKey));
    }
}
