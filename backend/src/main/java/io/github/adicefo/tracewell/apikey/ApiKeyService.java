package io.github.adicefo.tracewell.apikey;

import io.github.adicefo.tracewell.project.ProjectService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Every method checks project ownership first; key lookups are then scoped to that project. */
@Service
public class ApiKeyService {

    private final ApiKeyRepository keys;
    private final ProjectService projects;

    public ApiKeyService(ApiKeyRepository keys, ProjectService projects) {
        this.keys = keys;
        this.projects = projects;
    }

    @Transactional(readOnly = true)
    public List<ApiKey> list(UUID ownerId, UUID projectId) {
        projects.requireOwned(ownerId, projectId);
        return keys.findAllByProjectIdOrderByCreatedAtAsc(projectId);
    }

    @Transactional
    public CreatedApiKey create(UUID ownerId, UUID projectId, String name) {
        projects.requireOwned(ownerId, projectId);
        ApiKeys.GeneratedApiKey generated = ApiKeys.generate();
        ApiKey key = keys.saveAndFlush(new ApiKey(projectId, name.trim(), generated.prefix(), generated.hash()));
        return new CreatedApiKey(key, generated.key());
    }

    /** Revoking keeps the row (the UI still lists it as revoked); revoking twice is a no-op. */
    @Transactional
    public void revoke(UUID ownerId, UUID projectId, UUID keyId) {
        projects.requireOwned(ownerId, projectId);
        ApiKey key = keys.findByIdAndProjectId(keyId, projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "API key not found"));
        key.revoke(Instant.now());
    }

    /** The stored key plus its plain value, which exists only in this one response. */
    public record CreatedApiKey(ApiKey apiKey, String plainKey) {

        @Override
        public String toString() {
            return "CreatedApiKey[id=" + apiKey.getId() + "]";
        }
    }
}
