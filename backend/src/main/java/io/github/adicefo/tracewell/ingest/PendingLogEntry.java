package io.github.adicefo.tracewell.ingest;

import java.time.Instant;
import java.util.UUID;

/**
 * A validated, normalized entry waiting in {@link LogEntryQueue}: exactly one {@code log_entries} row.
 * Properties are already JSON so the writer thread only binds values.
 */
record PendingLogEntry(
        UUID projectId,
        Instant timestamp,
        Instant receivedAt,
        String level,
        String service,
        String logger,
        String message,
        String exceptionClass,
        String stackTrace,
        String propertiesJson) {
}
