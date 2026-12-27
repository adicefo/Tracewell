package io.github.adicefo.tracewell.errorgroup;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Query parameters of both error group endpoints (the group list and one group's entries).
 *
 * @param cursor {@code nextCursor} of the previous page
 */
record ErrorGroupPageRequest(String cursor, @Min(1) @Max(200) Integer limit) {
}
