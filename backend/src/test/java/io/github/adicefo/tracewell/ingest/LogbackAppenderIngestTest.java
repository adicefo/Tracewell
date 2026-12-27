package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.logback.TracewellAppender;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The real Logback appender against the real server over HTTP: proves the SDK and the ingestion
 * API agree on the payload, and that what the appender sends can be queried back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LogbackAppenderIngestTest extends ApiTestSupport {

    @LocalServerPort
    int port;

    private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
    private Logger logger;
    private TracewellAppender appender;

    @BeforeEach
    void createLogger() {
        // A logger of its own, so the server's own logs are not sent along.
        logger = context.getLogger("e2e." + UUID.randomUUID());
        logger.setAdditive(false);
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void stopAppender() {
        if (appender != null) {
            appender.stop();
            logger.detachAppender(appender);
        }
    }

    @Test
    void eventsSentByTheAppenderCanBeQueried() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "demo");
        startAppender(createApiKey(token, projectId));

        MDC.put("orderId", "1234");
        try {
            logger.error("Payment failed for order {}", 1234, new IllegalStateException("Card declined"));
        } finally {
            MDC.remove("orderId");
        }
        logger.info("Order placed");
        logger.debug("Cart loaded");
        // Stopping sends what is buffered; the server's batch writer then flushes within a second.
        appender.stop();
        assertThat(appender.getDroppedEvents()).isZero();

        List<Map<String, Object>> items = awaitLogs(token, projectId, 3);
        assertThat(items).extracting(item -> item.get("level")).containsExactlyInAnyOrder("ERROR", "INFO", "DEBUG");
        Map<String, Object> error = items.stream().filter(item -> item.get("level").equals("ERROR")).findFirst().orElseThrow();
        assertThat(error.get("message")).isEqualTo("Payment failed for order 1234");
        assertThat(error.get("service")).isEqualTo("demo-shop");
        assertThat(error.get("logger")).isEqualTo(logger.getName());
        assertThat(error.get("exceptionClass")).isEqualTo("java.lang.IllegalStateException");
        assertThat((String) error.get("stackTrace")).startsWith("java.lang.IllegalStateException: Card declined");
        assertThat(error.get("properties")).isEqualTo(Map.of("orderId", "1234"));
    }

    @Test
    void realExceptionsAreGroupedByWhereTheyWereThrown() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "demo");
        startAppender(createApiKey(token, projectId));

        // Same exception from the same place with different messages: one group. Another place: another group.
        for (int orderId = 1; orderId <= 3; orderId++) {
            try {
                chargeCard(orderId);
            } catch (IllegalStateException e) {
                logger.error("Payment failed for order {}", orderId, e);
            }
        }
        try {
            applyDiscount(null);
        } catch (NullPointerException e) {
            logger.error("Discount failed", e);
        }
        appender.stop();

        List<Map<String, Object>> groups = await().atMost(Duration.ofSeconds(10))
                .until(() -> errorGroups(token, projectId), items -> items.size() == 2);
        assertThat(groups).extracting(g -> g.get("title"), g -> g.get("occurrenceCount")).containsExactlyInAnyOrder(
                tuple("IllegalStateException in LogbackAppenderIngestTest.chargeCard", 3),
                tuple("NullPointerException in LogbackAppenderIngestTest.applyDiscount", 1));
    }

    private static void chargeCard(int orderId) {
        throw new IllegalStateException("Card declined for order " + orderId);
    }

    @SuppressWarnings({"DataFlowIssue", "ResultOfMethodCallIgnored"})
    private static void applyDiscount(String coupon) {
        coupon.trim();
    }

    private List<Map<String, Object>> errorGroups(String token, String projectId) throws Exception {
        String body = mvc.perform(withToken(get("/api/projects/{id}/error-groups", projectId), token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items");
    }

    @Test
    void revokedKeyIsRefusedAndTheAppenderDropsTheBatch() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "demo");
        String keyJson = createKey(token, projectId, "revoked");
        String keyId = JsonPath.read(keyJson, "$.id");
        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectId, keyId), token))
                .andExpect(status().isNoContent());
        startAppender(JsonPath.read(keyJson, "$.key"));

        logger.info("never stored");

        await().atMost(Duration.ofSeconds(10)).until(() -> appender.getDroppedEvents() == 1);
        assertThat(appender.isStarted()).isTrue();
        assertThat(logs(token, projectId)).isEmpty();
    }

    private void startAppender(String apiKey) {
        appender = new TracewellAppender();
        appender.setContext(context);
        appender.setName("tracewell-e2e");
        appender.setUrl("http://localhost:" + port);
        appender.setApiKey(apiKey);
        appender.setService("demo-shop");
        appender.setFlushIntervalMillis(100);
        appender.start();
        assertThat(appender.isStarted()).isTrue();
        logger.addAppender(appender);
    }

    private List<Map<String, Object>> awaitLogs(String token, String projectId, int count) {
        return await().atMost(Duration.ofSeconds(10)).until(() -> logs(token, projectId), items -> items.size() == count);
    }

    private List<Map<String, Object>> logs(String token, String projectId) throws Exception {
        String body = mvc.perform(withToken(get("/api/projects/{id}/logs", projectId), token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items");
    }
}
