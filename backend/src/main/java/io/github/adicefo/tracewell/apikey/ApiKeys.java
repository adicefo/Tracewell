package io.github.adicefo.tracewell.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Key format: {@code tw_} + 32 random bytes in base64url, e.g. {@code tw_Qm9vb...} (46 characters).
 * The first {@value #PREFIX_LENGTH} characters are stored in clear as the lookup prefix (and shown in the UI
 * so users can tell keys apart); the whole key is stored only as a SHA-256 hash.
 */
public final class ApiKeys {

    static final String KEY_START = "tw_";
    static final int RANDOM_BYTES = 32;
    // "tw_" + 9 random characters = 54 random bits: collisions (rejected by the unique index) are not a practical concern.
    static final int PREFIX_LENGTH = 12;

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    public static GeneratedApiKey generate() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        String key = KEY_START + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new GeneratedApiKey(key, prefixOf(key), hash(key));
    }

    public static String prefixOf(String key) {
        return key.substring(0, Math.min(PREFIX_LENGTH, key.length()));
    }

    /**
     * Plain SHA-256, not BCrypt: the key has 256 bits of entropy, so brute force is hopeless anyway,
     * and ingestion has to verify a key on every request, where a slow hash would hurt.
     */
    public static String hash(String key) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required on every Java platform", e);
        }
    }

    /** {@code key} is the only copy of the full key: return it to the user once, never store or log it. */
    public record GeneratedApiKey(String key, String prefix, String hash) {

        @Override
        public String toString() {
            return "GeneratedApiKey[prefix=" + prefix + "]";
        }
    }
}
