package io.github.adicefo.tracewell.apikey;

import java.util.UUID;

/**
 * The principal of an ingestion request. It holds no key material: only which key was used and the
 * project it belongs to, which is the only project the request may write to.
 */
public record AuthenticatedApiKey(UUID keyId, UUID projectId) {
}
