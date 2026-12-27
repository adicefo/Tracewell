package io.github.adicefo.tracewell.query;

import io.github.adicefo.tracewell.common.error.InvalidRequestException;
import io.github.adicefo.tracewell.project.ProjectService;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Checks ownership, turns the raw parameters into a {@link LogFilter} and cuts the result into pages. */
@Service
public class LogQueryService {

    static final int DEFAULT_LIMIT = 50;

    private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL");

    // Roughly the range of timestamptz; an Instant can go further, which PostgreSQL would answer with an error.
    private static final Instant MIN_TIMESTAMP = Instant.parse("-4711-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("+294276-12-31T00:00:00Z");

    private final ProjectService projects;
    private final LogQueryRepository logs;
    private final ObjectMapper mapper;

    LogQueryService(ProjectService projects, LogQueryRepository logs, ObjectMapper mapper) {
        this.projects = projects;
        this.logs = logs;
        this.mapper = mapper;
    }

    LogPage find(UUID ownerId, UUID projectId, LogQueryRequest request) {
        projects.requireOwned(ownerId, projectId);

        Map<String, String> errors = new TreeMap<>();
        LogFilter filter = parseFilter(request, errors);
        LogCursor cursor = parseCursor(request.cursor(), errors);
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return page(projectId, filter, cursor, request.limit());
    }

    /**
     * The entries of one error group, newest first, paged like {@link #find}. Checks ownership itself, so it is
     * safe to call with ids straight from a request.
     *
     * @param limit already validated (1-200) or null for the default
     */
    public LogPage findByFingerprint(UUID ownerId, UUID projectId, String fingerprint, String cursor, Integer limit) {
        projects.requireOwned(ownerId, projectId);

        Map<String, String> errors = new TreeMap<>();
        LogCursor parsedCursor = parseCursor(cursor, errors);
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return page(projectId, LogFilter.fingerprint(fingerprint), parsedCursor, limit);
    }

    private LogPage page(UUID projectId, LogFilter filter, LogCursor cursor, Integer requestedLimit) {
        int limit = requestedLimit != null ? requestedLimit : DEFAULT_LIMIT;
        // One extra row tells whether there is a next page without a separate count query.
        List<LogEntry> rows = logs.find(projectId, filter, cursor, limit + 1);
        if (rows.size() <= limit) {
            return new LogPage(rows, null);
        }
        List<LogEntry> items = rows.subList(0, limit);
        return new LogPage(items, LogCursor.after(items.getLast()).encode());
    }

    private LogFilter parseFilter(LogQueryRequest request, Map<String, String> errors) {
        checkTimestamp("from", request.from(), errors);
        checkTimestamp("to", request.to(), errors);
        if (request.from() != null && request.to() != null && !request.from().isBefore(request.to())) {
            errors.putIfAbsent("to", "must be after from");
        }
        return new LogFilter(request.from(), request.to(), parseLevels(request.level(), errors),
                blankToNull(request.service()), blankToNull(request.q()), parseProperty(request.prop(), errors), null);
    }

    private static Set<String> parseLevels(List<String> values, Map<String, String> errors) {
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

    /** {@code key=value} split at the first {@code =}, so values may contain one but keys may not. */
    private String parseProperty(String prop, Map<String, String> errors) {
        if (prop == null || prop.isBlank()) {
            return null;
        }
        int separator = prop.indexOf('=');
        if (separator < 0 || prop.substring(0, separator).isBlank()) {
            errors.put("prop", "must have the form key=value");
            return null;
        }
        return mapper.writeValueAsString(Map.of(prop.substring(0, separator), prop.substring(separator + 1)));
    }

    private static LogCursor parseCursor(String value, Map<String, String> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        LogCursor cursor = LogCursor.decode(value).filter(c -> isStorable(c.timestamp())).orElse(null);
        if (cursor == null) {
            errors.put("cursor", "must be the nextCursor of a previous page");
        }
        return cursor;
    }

    private static void checkTimestamp(String field, Instant value, Map<String, String> errors) {
        if (value != null && !isStorable(value)) {
            errors.put(field, "is out of range");
        }
    }

    private static boolean isStorable(Instant value) {
        return !value.isBefore(MIN_TIMESTAMP) && !value.isAfter(MAX_TIMESTAMP);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
