package io.github.adicefo.tracewell.livetail;

import io.github.adicefo.tracewell.common.error.InvalidRequestException;
import io.github.adicefo.tracewell.common.error.TooManyRequestsException;
import io.github.adicefo.tracewell.project.ProjectService;
import io.github.adicefo.tracewell.query.LogLevels;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
class LiveTailService {

    // Streams are tied to the token's expiry; a token without one (none are issued) still gets a bounded stream.
    private static final Duration MAX_LIFETIME = Duration.ofHours(1);
    private static final long RETRY_AFTER_SECONDS = 10;

    private final ProjectService projects;
    private final LiveTailBroker broker;
    private final LiveTailProperties properties;

    LiveTailService(ProjectService projects, LiveTailBroker broker, LiveTailProperties properties) {
        this.projects = projects;
        this.broker = broker;
        this.properties = properties;
    }

    /**
     * Opens a stream of the project's new entries, optionally only some levels.
     *
     * @param tokenExpiresAt the stream ends then, so it never outlives the token it was opened with
     */
    SseEmitter open(UUID userId, UUID projectId, List<String> level, Instant tokenExpiresAt) {
        projects.requireOwned(userId, projectId);

        Map<String, String> errors = new TreeMap<>();
        Set<String> levels = LogLevels.parse(level, errors);
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }

        LiveTailStream stream = new LiveTailStream(userId, projectId, levels, lifetime(tokenExpiresAt), properties,
                broker::unregister);
        switch (broker.register(stream)) {
            case REGISTERED -> stream.start();
            case LIMIT_REACHED -> throw new TooManyRequestsException(
                    "Too many live tail streams are open; close one and try again", RETRY_AFTER_SECONDS);
            case STOPPED -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Server is shutting down");
        }
        return stream.emitter();
    }

    private static Duration lifetime(Instant tokenExpiresAt) {
        if (tokenExpiresAt == null) {
            return MAX_LIFETIME;
        }
        Duration remaining = Duration.between(Instant.now(), tokenExpiresAt);
        // The JWT decoder already refused expired tokens; this only covers the last instant before expiry.
        return remaining.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : remaining;
    }
}
