package io.github.adicefo.tracewell.logback;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EntryJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LoggerContext CONTEXT = new LoggerContext();

    @Test
    void mapsEventFieldsToAnIngestEntry() {
        LoggingEvent event = event("com.example.Checkout", Level.WARN, "Order {} is slow", null, Map.of("orderId", "42"), "42");

        JsonNode entry = parse(EntryJson.toJson(event, "checkout", true));

        assertThat(entry.get("timestamp").asString()).isEqualTo("2026-01-01T12:00:00.123Z");
        assertThat(entry.get("level").asString()).isEqualTo("WARN");
        assertThat(entry.get("message").asString()).isEqualTo("Order 42 is slow");
        assertThat(entry.get("logger").asString()).isEqualTo("com.example.Checkout");
        assertThat(entry.get("service").asString()).isEqualTo("checkout");
        assertThat(entry.get("properties").get("orderId").asString()).isEqualTo("42");
        assertThat(entry.has("exceptionClass")).isFalse();
        assertThat(entry.has("stackTrace")).isFalse();
    }

    @Test
    void sendsExceptionClassAndFullStackTraceWithCauses() {
        Exception exception = new IllegalStateException("Payment failed", new java.net.SocketTimeoutException("Read timed out"));
        LoggingEvent event = event("com.example.Checkout", Level.ERROR, "Checkout failed", exception, Map.of());

        JsonNode entry = parse(EntryJson.toJson(event, null, true));

        assertThat(entry.get("exceptionClass").asString()).isEqualTo("java.lang.IllegalStateException");
        assertThat(entry.get("stackTrace").asString())
                .startsWith("java.lang.IllegalStateException: Payment failed")
                .contains("\tat io.github.adicefo.tracewell.logback.EntryJsonTest.")
                .contains("Caused by: java.net.SocketTimeoutException: Read timed out");
    }

    @Test
    void leavesOutEmptyOptionalFields() {
        LoggingEvent event = event("com.example.Checkout", Level.INFO, null, null, Map.of());

        JsonNode entry = parse(EntryJson.toJson(event, "  ", true));

        assertThat(entry.get("message").asString()).isEmpty();
        assertThat(entry.has("service")).isFalse();
        assertThat(entry.has("properties")).isFalse();
    }

    @Test
    void escapesCharactersThatWouldBreakTheJson() {
        String message = "quote \" backslash \\ newline \n tab \t control \u0001 nul \u0000 unicode é 🚀 </script>";
        LoggingEvent event = event("com.example.Checkout", Level.INFO, message, null, Map.of("k\"ey", "va\\lue\n"));

        JsonNode entry = parse(EntryJson.toJson(event, null, true));

        assertThat(entry.get("message").asString()).isEqualTo(message);
        assertThat(entry.get("properties").get("k\"ey").asString()).isEqualTo("va\\lue\n");
    }

    @Test
    void cutsFieldsToTheServerLimitsSoTheBatchIsNotRejected() {
        Exception exception = new IllegalStateException("x".repeat(70_000));
        LoggingEvent event = event("l".repeat(600), Level.ERROR, "m".repeat(40_000), exception, Map.of());

        JsonNode entry = parse(EntryJson.toJson(event, "s".repeat(300), true));

        assertThat(entry.get("message").asString()).hasSize(EntryJson.MAX_MESSAGE);
        assertThat(entry.get("stackTrace").asString()).hasSize(EntryJson.MAX_STACK_TRACE);
        assertThat(entry.get("logger").asString()).hasSize(EntryJson.MAX_LOGGER);
        assertThat(entry.get("service").asString()).hasSize(EntryJson.MAX_SERVICE);
    }

    @Test
    void keepsAtMostTwentyValidProperties() {
        Map<String, String> mdc = new HashMap<>();
        for (int i = 10; i < 35; i++) {
            mdc.put("key" + i, "value" + i);
        }
        mdc.put("k".repeat(101), "skipped: key too long");
        mdc.put(" ", "skipped: blank key");
        mdc.put("aLongValue", "v".repeat(2_000));
        LoggingEvent event = event("com.example.Checkout", Level.INFO, "hi", null, mdc);

        JsonNode properties = parse(EntryJson.toJson(event, null, true)).get("properties");

        assertThat(properties.size()).isEqualTo(EntryJson.MAX_PROPERTIES);
        // Sorted by key, so the kept ones are predictable.
        assertThat(properties.get("aLongValue").asString()).hasSize(EntryJson.MAX_PROPERTY_VALUE);
        assertThat(properties.has("key10")).isTrue();
        assertThat(properties.has("key28")).isTrue();
        assertThat(properties.has("key29")).isFalse();
        assertThat(properties.has(" ")).isFalse();
    }

    @Test
    void sendsNoPropertiesWhenMdcIsDisabled() {
        LoggingEvent event = event("com.example.Checkout", Level.INFO, "hi", null, Map.of("userId", "7"));

        assertThat(parse(EntryJson.toJson(event, null, false)).has("properties")).isFalse();
    }

    @Test
    void truncationNeverSplitsASurrogatePair() {
        String rocket = "🚀";

        assertThat(EntryJson.truncate("ab" + rocket, 3)).isEqualTo("ab");
        assertThat(EntryJson.truncate("ab" + rocket, 4)).isEqualTo("ab" + rocket);
        assertThat(EntryJson.truncate("abc", 2)).isEqualTo("ab");
    }

    private static LoggingEvent event(String loggerName, Level level, String message, Throwable throwable,
                                      Map<String, String> mdc, Object... args) {
        Logger logger = CONTEXT.getLogger(loggerName);
        LoggingEvent event = new LoggingEvent(Logger.class.getName(), logger, level, message, throwable, args);
        event.setInstant(Instant.parse("2026-01-01T12:00:00.123Z"));
        event.setMDCPropertyMap(mdc);
        return event;
    }

    private static JsonNode parse(byte[] json) {
        return JSON.readTree(json);
    }
}
