package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.adicefo.tracewell.ApiTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/** Two requests per key, then one more per hour: no refill can happen while the test runs. */
@TestPropertySource(properties = {
        "tracewell.ingest.rate-limit.capacity=2",
        "tracewell.ingest.rate-limit.refill-tokens=1",
        "tracewell.ingest.rate-limit.refill-period=1h"
})
class IngestRateLimitApiTest extends ApiTestSupport {

    @Test
    void requestsOverTheLimitAre429WithRetryAfter() throws Exception {
        String token = newUserToken();
        String key = createApiKey(token, createProject(token, "app"));

        ingest(key).andExpect(status().isAccepted());
        ingest(key).andExpect(status().isAccepted());
        MvcResult limited = ingest(key)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value("Rate limit exceeded for this API key"))
                .andReturn();

        // Next token arrives within the hour.
        long retryAfter = Long.parseLong(limited.getResponse().getHeader("Retry-After"));
        assertThat(retryAfter).isBetween(3000L, 3601L);
    }

    @Test
    void limitIsPerKey() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String first = createApiKey(token, projectId);
        String second = createApiKey(token, projectId);

        ingest(first).andExpect(status().isAccepted());
        ingest(first).andExpect(status().isAccepted());
        ingest(first).andExpect(status().isTooManyRequests());

        ingest(second).andExpect(status().isAccepted());
    }

    private ResultActions ingest(String apiKey) throws Exception {
        return mvc.perform(json(post("/api/ingest"), """
                {"entries": [{"level": "INFO", "message": "hello"}]}
                """).header("X-API-Key", apiKey));
    }
}
