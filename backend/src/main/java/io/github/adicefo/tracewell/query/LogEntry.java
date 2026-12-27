package io.github.adicefo.tracewell.query;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;

/**
 * One log entry as returned to the UI.
 *
 * @param properties JSON object straight from the {@code jsonb} column, so there is no need to parse
 *                   and re-serialize it
 */
public record LogEntry(
        long id,
        Instant timestamp,
        Instant receivedAt,
        String level,
        String service,
        String logger,
        String message,
        String exceptionClass,
        String stackTrace,
        @JsonRawValue String properties) {
}
