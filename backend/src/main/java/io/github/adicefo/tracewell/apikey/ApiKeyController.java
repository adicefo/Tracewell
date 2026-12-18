package io.github.adicefo.tracewell.apikey;

import io.github.adicefo.tracewell.auth.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}/keys")
class ApiKeyController {

    private final ApiKeyService apiKeyService;

    ApiKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @GetMapping
    List<ApiKeyResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId) {
        return apiKeyService.list(CurrentUser.id(jwt), projectId).stream().map(ApiKeyResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CreatedApiKeyResponse create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId,
                                 @Valid @RequestBody CreateApiKeyRequest request) {
        ApiKeyService.CreatedApiKey created = apiKeyService.create(CurrentUser.id(jwt), projectId, request.name());
        ApiKey key = created.apiKey();
        return new CreatedApiKeyResponse(key.getId(), key.getName(), key.getKeyPrefix(), created.plainKey(),
                key.getCreatedAt());
    }

    @DeleteMapping("/{keyId}")
    ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId,
                                @PathVariable UUID keyId) {
        apiKeyService.revoke(CurrentUser.id(jwt), projectId, keyId);
        return ResponseEntity.noContent().build();
    }

    record CreateApiKeyRequest(@NotBlank @Size(max = 100) String name) {
    }

    /** Never contains the key or its hash: after creation only the prefix is shown. */
    record ApiKeyResponse(UUID id, String name, String prefix, Instant createdAt, Instant lastUsedAt,
                          Instant revokedAt) {

        static ApiKeyResponse from(ApiKey key) {
            return new ApiKeyResponse(key.getId(), key.getName(), key.getKeyPrefix(), key.getCreatedAt(),
                    key.getLastUsedAt(), key.getRevokedAt());
        }
    }

    /** The only response that ever carries the full key. */
    record CreatedApiKeyResponse(UUID id, String name, String prefix, String key, Instant createdAt) {

        @Override
        public String toString() {
            return "CreatedApiKeyResponse[id=" + id + ", prefix=" + prefix + "]";
        }
    }
}
