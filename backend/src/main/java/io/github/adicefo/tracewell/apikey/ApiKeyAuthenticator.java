package io.github.adicefo.tracewell.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Checks the {@code X-API-Key} of an ingestion request against the stored prefix and hash. */
@Service
public class ApiKeyAuthenticator {

    // Updating last_used_at on every batch would add a write per request; the UI only needs minute precision.
    static final Duration LAST_USED_RESOLUTION = Duration.ofMinutes(1);

    // Real keys are 46 characters. Anything far longer is garbage and not worth a database lookup.
    private static final int MAX_KEY_LENGTH = 100;

    private final ApiKeyRepository keys;

    public ApiKeyAuthenticator(ApiKeyRepository keys) {
        this.keys = keys;
    }

    /**
     * Returns the key's identity when it exists, matches and is not revoked; empty otherwise.
     * The database is read on every call, so a revoked key stops working immediately.
     */
    @Transactional
    public Optional<AuthenticatedApiKey> authenticate(String presentedKey) {
        if (presentedKey == null || presentedKey.isBlank() || presentedKey.length() > MAX_KEY_LENGTH) {
            return Optional.empty();
        }
        // An unknown prefix answers faster than a wrong key with a known prefix. That only reveals whether
        // a prefix exists, and prefixes are not secret (the UI shows them); the hash comparison is constant-time.
        Optional<ApiKey> found = keys.findByKeyPrefix(ApiKeys.prefixOf(presentedKey));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ApiKey key = found.get();
        if (!hashMatches(key, presentedKey) || key.isRevoked()) {
            return Optional.empty();
        }

        Instant now = Instant.now();
        if (key.getLastUsedAt() == null || key.getLastUsedAt().isBefore(now.minus(LAST_USED_RESOLUTION))) {
            keys.touchLastUsed(key.getId(), now);
        }
        return Optional.of(new AuthenticatedApiKey(key.getId(), key.getProjectId()));
    }

    private static boolean hashMatches(ApiKey key, String presentedKey) {
        return MessageDigest.isEqual(
                key.getKeyHash().getBytes(StandardCharsets.US_ASCII),
                ApiKeys.hash(presentedKey).getBytes(StandardCharsets.US_ASCII));
    }
}
