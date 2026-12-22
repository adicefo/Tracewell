package io.github.adicefo.tracewell.logback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.status.Status;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;

class TracewellAppenderTest {

    private static final String API_KEY = "tw_test-key-0123456789abcdefghijklmnopqrstuvw";
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
    private FakeTracewell server;
    private TracewellAppender appender;
    private Logger logger;

    @BeforeEach
    void startServer() throws Exception {
        server = new FakeTracewell();
        // A logger of its own per test, not attached to the console, so tests never see each other's events.
        logger = context.getLogger("test." + UUID.randomUUID());
        logger.setAdditive(false);
        logger.setLevel(Level.TRACE);
    }

    @AfterEach
    void stop() {
        if (appender != null) {
            appender.stop();
            logger.detachAppender(appender);
        }
        server.close();
    }

    @Test
    void sendsEventsInOneBatchWithTheApiKey() {
        start(appender -> appender.setFlushIntervalMillis(200));

        MDC.put("orderId", "42");
        try {
            logger.info("Order {} placed", 42);
        } finally {
            MDC.remove("orderId");
        }
        logger.warn("Payment slow");
        logger.error("Payment failed", new IllegalStateException("declined"));

        await().atMost(WAIT).until(() -> server.entries().size() == 3);
        assertThat(server.requests()).hasSize(1);
        FakeTracewell.Request request = server.requests().getFirst();
        assertThat(request.apiKey()).isEqualTo(API_KEY);
        assertThat(request.contentType()).isEqualTo("application/json");

        List<JsonNode> entries = request.entries();
        assertThat(entries).extracting(entry -> entry.get("level").asString()).containsExactly("INFO", "WARN", "ERROR");
        assertThat(entries.get(0).get("message").asString()).isEqualTo("Order 42 placed");
        assertThat(entries.get(0).get("service").asString()).isEqualTo("demo");
        assertThat(entries.get(0).get("logger").asString()).isEqualTo(logger.getName());
        assertThat(entries.get(0).get("properties").get("orderId").asString()).isEqualTo("42");
        // MDC is captured when the event is logged, not when it is sent.
        assertThat(entries.get(1).has("properties")).isFalse();
        assertThat(entries.get(2).get("exceptionClass").asString()).isEqualTo("java.lang.IllegalStateException");
    }

    @Test
    void sendsFullBatchesWithoutWaitingAndTheRestOnStop() {
        start(appender -> {
            appender.setBatchSize(10);
            appender.setFlushIntervalMillis(60_000);
        });

        for (int i = 0; i < 25; i++) {
            logger.info("event {}", i);
        }

        await().atMost(WAIT).until(() -> server.requests().size() == 2);
        assertThat(server.requests()).allSatisfy(request -> assertThat(request.entries()).hasSize(10));

        appender.stop();

        assertThat(server.requests()).hasSize(3);
        assertThat(server.requests().get(2).entries()).hasSize(5);
        assertThat(server.entries()).extracting(entry -> entry.get("message").asString())
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, 25).mapToObj(i -> "event " + i).toList());
        assertThat(appender.getDroppedEvents()).isZero();
    }

    @Test
    void keepsEachRequestUnderMaxBatchBytes() {
        start(appender -> {
            appender.setMaxBatchBytes(4_096);
            appender.setFlushIntervalMillis(100);
        });

        for (int i = 0; i < 20; i++) {
            logger.info("x".repeat(1_000));
        }

        await().atMost(WAIT).until(() -> server.entries().size() == 20);
        assertThat(server.requests()).hasSizeGreaterThan(4)
                .allSatisfy(request -> assertThat(request.bodyBytes()).isLessThanOrEqualTo(4_096));
    }

    @Test
    void retriesAfterServerErrorsAndHonoursRetryAfter() {
        server.respond(503, null).respond(429, "1");
        start(appender -> {
            appender.setFlushIntervalMillis(10);
            appender.setRetryDelayMillis(10);
        });

        long started = System.nanoTime();
        logger.info("eventually delivered");

        await().atMost(WAIT).until(() -> server.entries().size() == 1);
        assertThat(server.attempts()).isEqualTo(3);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
        assertThat(appender.getDroppedEvents()).isZero();
    }

    @Test
    void dropsABatchAfterMaxRetriesAndKeepsSending() {
        server.respond(500, null).respond(500, null).respond(500, null);
        start(appender -> {
            appender.setFlushIntervalMillis(10);
            appender.setRetryDelayMillis(1);
            appender.setMaxRetries(2);
        });

        logger.info("lost");
        await().atMost(WAIT).until(() -> appender.getDroppedEvents() == 1);
        logger.info("delivered");

        await().atMost(WAIT).until(() -> server.entries().size() == 1);
        assertThat(server.entries().getFirst().get("message").asString()).isEqualTo("delivered");
        assertThat(warnings()).anyMatch(message -> message.contains("dropped 1 log events: HTTP 500, gave up after 3 attempts"));
    }

    @Test
    void dropsARejectedBatchWithoutRetryingAndNeverReportsTheKey() {
        server.respond(401, null);
        start(appender -> appender.setFlushIntervalMillis(10));

        logger.info("refused");

        await().atMost(WAIT).until(() -> appender.getDroppedEvents() == 1);
        assertThat(server.attempts()).isEqualTo(1);
        assertThat(warnings()).anyMatch(message -> message.contains("HTTP 401 (unknown or revoked API key)"))
                .noneMatch(message -> message.contains(API_KEY));
    }

    @Test
    void loggingNeverWaitsForAHangingServerAndDropsWhenTheBufferIsFull() {
        server.hang();
        start(appender -> {
            appender.setQueueSize(100);
            appender.setBatchSize(10);
            appender.setFlushIntervalMillis(10);
            appender.setShutdownTimeoutMillis(100);
        });

        long started = System.nanoTime();
        for (int i = 0; i < 10_000; i++) {
            logger.info("event {}", i);
        }
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(took).isLessThan(Duration.ofSeconds(3));
        // At most one batch in flight plus a full buffer can be waiting; the rest is dropped.
        assertThat(appender.getDroppedEvents()).isGreaterThanOrEqualTo(10_000 - 100 - 10);

        appender.stop();
        assertThat(appender.getDroppedEvents()).isEqualTo(10_000);
        assertThat(warnings()).anyMatch(message -> message.contains("buffer was full"));
    }

    @Test
    void survivesAnUnreachableServer() {
        start(appender -> {
            appender.setUrl("http://localhost:1");
            appender.setFlushIntervalMillis(10);
            appender.setRetryDelayMillis(1);
            appender.setMaxRetries(1);
            appender.setTimeoutMillis(1_000);
        });

        logger.error("nobody listens", new RuntimeException("boom"));

        await().atMost(WAIT).until(() -> appender.getDroppedEvents() == 1);
        assertThat(appender.isStarted()).isTrue();
    }

    @Test
    void stopGivesUpAfterTheShutdownTimeout() {
        server.hang();
        start(appender -> {
            appender.setFlushIntervalMillis(10);
            appender.setShutdownTimeoutMillis(200);
        });
        for (int i = 0; i < 5; i++) {
            logger.info("stuck {}", i);
        }
        await().atMost(WAIT).until(() -> server.attempts() == 1);

        long started = System.nanoTime();
        appender.stop();

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        assertThat(appender.getDroppedEvents()).isEqualTo(5);
        assertThat(warnings()).anyMatch(message -> message.contains("not sent") || message.contains("dropped"));
    }

    @Test
    void staysInactiveWithoutApiKeyInsteadOfFailing() {
        start(appender -> appender.setApiKey(" "));

        logger.info("goes nowhere");

        assertThat(appender.isStarted()).isFalse();
        assertThat(warnings()).anyMatch(message -> message.contains("is disabled: apiKey is not set"));
        assertThat(server.attempts()).isZero();
    }

    @Test
    void staysInactiveWithAnInvalidUrlOrBatchSize() {
        start(appender -> appender.setUrl("localhost:8080"));
        assertThat(appender.isStarted()).isFalse();

        TracewellAppender tooLarge = configured(appender -> appender.setBatchSize(501));
        tooLarge.start();
        assertThat(tooLarge.isStarted()).isFalse();
        assertThat(warnings()).anyMatch(message -> message.contains("url must be an http(s) URL"))
                .anyMatch(message -> message.contains("batchSize must be between 1 and 500"));
    }

    @Test
    void acceptsATrailingSlashInTheUrl() {
        start(appender -> {
            appender.setUrl(server.url() + "/");
            appender.setFlushIntervalMillis(10);
        });

        logger.info("hello");

        await().atMost(WAIT).until(() -> server.entries().size() == 1);
    }

    private void start(Consumer<TracewellAppender> customizer) {
        appender = configured(customizer);
        appender.start();
        logger.addAppender(appender);
    }

    private TracewellAppender configured(Consumer<TracewellAppender> customizer) {
        TracewellAppender configured = new TracewellAppender();
        configured.setContext(context);
        configured.setName("tracewell-" + UUID.randomUUID());
        configured.setUrl(server.url());
        configured.setApiKey(API_KEY);
        configured.setService("demo");
        customizer.accept(configured);
        return configured;
    }

    /** Status warnings of the appender under test (other tests' appenders share the context). */
    private List<String> warnings() {
        return context.getStatusManager().getCopyOfStatusList().stream()
                .filter(status -> status.getLevel() == Status.WARN)
                .filter(status -> status.getOrigin() == appender || status.getMessage().contains("disabled")
                        || status.getMessage().contains("batchSize"))
                .map(Status::getMessage)
                .toList();
    }
}
