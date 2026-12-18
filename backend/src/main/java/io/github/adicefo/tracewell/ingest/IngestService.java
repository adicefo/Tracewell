package io.github.adicefo.tracewell.ingest;

import io.github.adicefo.tracewell.apikey.AuthenticatedApiKey;
import io.github.adicefo.tracewell.common.error.TooManyRequestsException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * Accepts a validated batch: rate limit, configurable limits, normalization, then the queue.
 * Nothing here touches the database; {@link LogBatchWriter} does that in the background.
 */
@Service
public class IngestService {

    // The writer usually frees space within one flush; a short hint keeps well-behaved clients moving.
    static final long QUEUE_FULL_RETRY_AFTER_SECONDS = 1;

    private final IngestProperties properties;
    private final IngestRateLimiter rateLimiter;
    private final LogEntryQueue queue;
    private final ObjectMapper mapper;

    public IngestService(IngestProperties properties, IngestRateLimiter rateLimiter, LogEntryQueue queue,
                         ObjectMapper mapper) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.queue = queue;
        this.mapper = mapper;
    }

    /** Returns the number of accepted entries; the batch is queued whole or rejected whole. */
    public int ingest(AuthenticatedApiKey key, List<IngestRequest.Entry> entries) {
        rateLimiter.acquire(key.keyId());
        checkLimits(entries);

        Instant receivedAt = Instant.now();
        List<PendingLogEntry> pending = entries.stream()
                .map(entry -> normalize(key, receivedAt, entry))
                .toList();
        if (!queue.offerAll(pending)) {
            throw new TooManyRequestsException("Ingestion queue is full, retry later", QUEUE_FULL_RETRY_AFTER_SECONDS);
        }
        return pending.size();
    }

    /** Same 400 shape as Bean Validation errors: an {@code errors} map from field path to message. */
    private void checkLimits(List<IngestRequest.Entry> entries) {
        Map<String, String> errors = new TreeMap<>();
        if (entries.size() > properties.maxBatchSize()) {
            errors.put("entries", "at most " + properties.maxBatchSize() + " entries per batch");
        }
        for (int i = 0; i < entries.size() && errors.size() < 20; i++) {
            Map<String, String> props = entries.get(i).properties();
            if (props != null && props.size() > properties.maxProperties()) {
                errors.put("entries[" + i + "].properties", "at most " + properties.maxProperties() + " properties");
            }
        }
        if (!errors.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed");
            problem.setProperty("errors", errors);
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
        }
    }

    private PendingLogEntry normalize(AuthenticatedApiKey key, Instant receivedAt, IngestRequest.Entry entry) {
        return new PendingLogEntry(
                // Always the key's project: nothing in the payload can choose where entries are written.
                key.projectId(),
                entry.timestamp() != null ? entry.timestamp() : receivedAt,
                receivedAt,
                entry.level().strip().toUpperCase(Locale.ROOT),
                optional(entry.service()),
                optional(entry.logger()),
                truncate(withoutNul(entry.message()), properties.maxMessageLength()),
                optional(entry.exceptionClass()),
                truncate(withoutNul(entry.stackTrace()), properties.maxStackTraceLength()),
                propertiesJson(entry.properties()));
    }

    private String propertiesJson(Map<String, String> props) {
        Map<String, String> clean = new LinkedHashMap<>();
        if (props != null) {
            props.forEach((name, value) -> clean.put(withoutNul(name), withoutNul(value)));
        }
        return mapper.writeValueAsString(clean);
    }

    /** Trimmed, NUL-free, and null instead of blank. */
    private static String optional(String value) {
        String clean = withoutNul(value);
        if (clean == null || clean.isBlank()) {
            return null;
        }
        return clean.strip();
    }

    /**
     * PostgreSQL rejects the NUL character in text and jsonb. Left in, one entry would fail the whole
     * batch insert, so it is removed here, where the request can still be answered.
     */
    static String withoutNul(String value) {
        return value == null || value.indexOf('\0') < 0 ? value : value.replace("\0", "");
    }

    /** Cuts to {@code max} characters without splitting a surrogate pair (an emoji, for example). */
    static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }
}
