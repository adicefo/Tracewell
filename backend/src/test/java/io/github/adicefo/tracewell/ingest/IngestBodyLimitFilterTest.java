package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.adicefo.tracewell.common.error.ProblemWriter;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API test covers bodies with a Content-Length (MockMvc always sets one); this covers chunked
 * uploads, where the size is only known while reading.
 */
class IngestBodyLimitFilterTest {

    private final IngestBodyLimitFilter filter = new IngestBodyLimitFilter(10, new ProblemWriter(new JsonMapper()));

    @Test
    void chunkedBodyOverTheLimitIs413() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(chunked("12345678901"), response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void chunkedBodyWithinTheLimitIsPassedOnIntact() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(chunked("1234567890"), response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        byte[] passedOn = chain.getRequest().getInputStream().readAllBytes();
        assertThat(new String(passedOn, StandardCharsets.UTF_8)).isEqualTo("1234567890");
    }

    /** A request that, like a chunked upload, does not announce its length. */
    private static MockHttpServletRequest chunked(String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ingest") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }
}
