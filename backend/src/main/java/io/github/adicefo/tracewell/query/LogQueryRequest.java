package io.github.adicefo.tracewell.query;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * Query parameters of {@code GET /api/projects/{id}/logs}, as sent. Every filter is optional and a blank
 * one counts as absent. {@link LogQueryService} checks and parses what annotations can't.
 *
 * @param level  one or more levels, comma-separated or repeated
 * @param q      web-search style text query on the message
 * @param prop   one custom property as {@code key=value}
 * @param cursor {@code nextCursor} of the previous page
 */
record LogQueryRequest(
        Instant from,
        Instant to,
        List<String> level,
        @Size(max = 200) @Pattern(regexp = NO_NUL, message = NO_NUL_MESSAGE) String service,
        @Size(max = 500) @Pattern(regexp = NO_NUL, message = NO_NUL_MESSAGE) String q,
        // Longest property ingestion accepts: 100 (key) + 1 ("=") + 1024 (value).
        @Size(max = 1125) @Pattern(regexp = NO_NUL, message = NO_NUL_MESSAGE) String prop,
        String cursor,
        @Min(1) @Max(200) Integer limit) {

    // PostgreSQL refuses NUL in text parameters, which would surface as a 500.
    private static final String NO_NUL = "[^\\x00]*";
    private static final String NO_NUL_MESSAGE = "must not contain NUL characters";
}
