package io.github.adicefo.tracewell.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/**
 * Turns a Logback event into one entry of the {@code POST /api/ingest} body.
 *
 * <p>Every field is cut to the server's limits here. The server rejects a whole batch with 400 when
 * one entry has an over-long field or too many properties, so a single unusual event would otherwise
 * cost every event sent with it. Messages and stack traces are cut to the server's default lengths,
 * which also keeps any single entry far below the 1 MB request limit.
 *
 * <p>Hand-written JSON instead of a JSON library: the appender lives inside other people's
 * applications, and a Jackson dependency could clash with the version they use.
 */
final class EntryJson {

    static final int MAX_MESSAGE = 32_768;
    static final int MAX_STACK_TRACE = 65_536;
    static final int MAX_SERVICE = 200;
    static final int MAX_LOGGER = 500;
    static final int MAX_EXCEPTION_CLASS = 500;
    static final int MAX_PROPERTIES = 20;
    static final int MAX_PROPERTY_KEY = 100;
    static final int MAX_PROPERTY_VALUE = 1024;

    private EntryJson() {
    }

    /** The entry as UTF-8 JSON bytes, ready to be joined into a batch. */
    static byte[] toJson(ILoggingEvent event, String service, boolean includeMdc) {
        StringBuilder json = new StringBuilder(256);
        json.append("{\"timestamp\":");
        string(json, event.getInstant().toString());
        json.append(",\"level\":");
        string(json, event.getLevel().toString());
        json.append(",\"message\":");
        String message = event.getFormattedMessage();
        string(json, truncate(message == null ? "" : message, MAX_MESSAGE));
        optionalField(json, "logger", truncate(event.getLoggerName(), MAX_LOGGER));
        optionalField(json, "service", truncate(service, MAX_SERVICE));

        IThrowableProxy exception = event.getThrowableProxy();
        if (exception != null) {
            optionalField(json, "exceptionClass", truncate(exception.getClassName(), MAX_EXCEPTION_CLASS));
            optionalField(json, "stackTrace", truncate(ThrowableProxyUtil.asString(exception), MAX_STACK_TRACE));
        }

        if (includeMdc) {
            properties(json, event.getMDCPropertyMap());
        }
        json.append('}');
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void properties(StringBuilder json, Map<String, String> mdc) {
        if (mdc == null || mdc.isEmpty()) {
            return;
        }
        int kept = 0;
        // Sorted, so the same properties are kept every time when an MDC holds more than the limit.
        for (Map.Entry<String, String> entry : new TreeMap<>(mdc).entrySet()) {
            String key = entry.getKey();
            // Long keys are skipped, not cut: two cut keys could collide and silently overwrite each other.
            if (key.isBlank() || key.length() > MAX_PROPERTY_KEY || entry.getValue() == null) {
                continue;
            }
            json.append(kept == 0 ? ",\"properties\":{" : ",");
            string(json, key);
            json.append(':');
            string(json, truncate(entry.getValue(), MAX_PROPERTY_VALUE));
            if (++kept == MAX_PROPERTIES) {
                break;
            }
        }
        if (kept > 0) {
            json.append('}');
        }
    }

    private static void optionalField(StringBuilder json, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        json.append(",\"").append(name).append("\":");
        string(json, value);
    }

    /** Cuts to at most {@code max} chars without splitting a surrogate pair (which would garble the last character). */
    static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }

    static void string(StringBuilder json, String value) {
        json.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (c < 0x20) {
                        json.append(String.format("\\u%04x", (int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
        json.append('"');
    }
}
