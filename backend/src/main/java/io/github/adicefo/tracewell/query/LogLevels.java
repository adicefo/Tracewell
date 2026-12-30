package io.github.adicefo.tracewell.query;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The {@code level} parameter as the log query and the live tail both read it. */
public final class LogLevels {

    private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL");

    private LogLevels() {
    }

    /**
     * Any case, comma-separated or repeated (Spring splits the commas); blank values are skipped.
     * An unknown level adds a message under {@code level} to {@code errors}.
     *
     * @return the levels in upper case; empty means "all levels"
     */
    public static Set<String> parse(List<String> values, Map<String, String> errors) {
        Set<String> levels = new LinkedHashSet<>();
        for (String value : values == null ? List.<String>of() : values) {
            String level = value.strip().toUpperCase(Locale.ROOT);
            if (level.isEmpty()) {
                continue;
            }
            if (!LEVELS.contains(level)) {
                errors.put("level", "must be one or more of TRACE, DEBUG, INFO, WARN, ERROR, FATAL");
            }
            levels.add(level);
        }
        return levels;
    }
}
