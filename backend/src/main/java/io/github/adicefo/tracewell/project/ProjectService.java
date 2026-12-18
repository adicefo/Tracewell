package io.github.adicefo.tracewell.project;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProjectService {

    private final ProjectRepository projects;

    public ProjectService(ProjectRepository projects) {
        this.projects = projects;
    }

    @Transactional(readOnly = true)
    public List<Project> list(UUID ownerId) {
        return projects.findAllByOwnerIdOrderByCreatedAtAsc(ownerId);
    }

    @Transactional
    public Project create(UUID ownerId, String name) {
        return projects.saveAndFlush(new Project(ownerId, name.trim()));
    }

    @Transactional(readOnly = true)
    public Project get(UUID ownerId, UUID projectId) {
        return projects.findByIdAndOwnerId(projectId, ownerId).orElseThrow(ProjectService::notFound);
    }

    /** Keys and log entries go with it (ON DELETE CASCADE in the schema). */
    @Transactional
    public void delete(UUID ownerId, UUID projectId) {
        projects.delete(get(ownerId, projectId));
    }

    /**
     * The ownership check every project-scoped feature (keys, logs, error groups) runs first.
     * Someone else's project answers 404, not 403, so ids of other users' projects can't be probed.
     */
    @Transactional(readOnly = true)
    public void requireOwned(UUID ownerId, UUID projectId) {
        if (!projects.existsByIdAndOwnerId(projectId, ownerId)) {
            throw notFound();
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found");
    }
}
