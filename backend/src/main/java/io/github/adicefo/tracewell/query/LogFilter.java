package io.github.adicefo.tracewell.query;

import java.time.Instant;
import java.util.Set;

/**
 * Parsed and validated filters; {@code null} (or an empty level set) means "don't filter".
 *
 * @param from           inclusive
 * @param to             exclusive, so adjacent ranges never show an entry twice
 * @param propertiesJson JSON object the entry's properties must contain
 * @param fingerprint    entries of one error group; not a query parameter, only set by the error group drill-down
 */
record LogFilter(Instant from, Instant to, Set<String> levels, String service, String text, String propertiesJson,
                 String fingerprint) {

    static LogFilter fingerprint(String fingerprint) {
        return new LogFilter(null, null, Set.of(), null, null, null, fingerprint);
    }
}
