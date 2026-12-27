package io.github.adicefo.tracewell.errorgroup;

import io.github.adicefo.tracewell.common.error.InvalidRequestException;
import io.github.adicefo.tracewell.project.ProjectService;
import io.github.adicefo.tracewell.query.LogPage;
import io.github.adicefo.tracewell.query.LogQueryService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ErrorGroupService {

    static final int DEFAULT_LIMIT = 50;

    private final ProjectService projects;
    private final ErrorGroupRepository groups;
    private final LogQueryService logs;

    ErrorGroupService(ProjectService projects, ErrorGroupRepository groups, LogQueryService logs) {
        this.projects = projects;
        this.groups = groups;
        this.logs = logs;
    }

    ErrorGroupPage list(UUID ownerId, UUID projectId, ErrorGroupPageRequest request) {
        projects.requireOwned(ownerId, projectId);
        ErrorGroupCursor cursor = parseCursor(request.cursor());

        int limit = request.limit() != null ? request.limit() : DEFAULT_LIMIT;
        // One extra row tells whether there is a next page without a separate count query.
        List<ErrorGroup> rows = groups.findPage(projectId, cursor, limit + 1);
        if (rows.size() <= limit) {
            return new ErrorGroupPage(rows, null);
        }
        List<ErrorGroup> items = rows.subList(0, limit);
        return new ErrorGroupPage(items, ErrorGroupCursor.after(items.getLast()).encode());
    }

    /** A group of another project (or user) answers 404, like a missing one. */
    ErrorGroupLogs logs(UUID ownerId, UUID projectId, UUID groupId, ErrorGroupPageRequest request) {
        projects.requireOwned(ownerId, projectId);
        ErrorGroupRepository.StoredGroup stored = groups.find(projectId, groupId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Error group not found"));
        LogPage page = logs.findByFingerprint(ownerId, projectId, stored.fingerprint(), request.cursor(),
                request.limit());
        return new ErrorGroupLogs(stored.group(), page.items(), page.nextCursor());
    }

    private static ErrorGroupCursor parseCursor(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return ErrorGroupCursor.decode(value)
                .orElseThrow(() -> new InvalidRequestException(
                        Map.of("cursor", "must be the nextCursor of a previous page")));
    }
}
