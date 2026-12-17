package io.github.adicefo.tracewell.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * HS256 (one shared secret) is enough because the backend both issues and validates the tokens;
 * RSA key pairs only pay off when other services must verify tokens without being able to mint them.
 */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

    static final String ISSUER = "tracewell";

    // HS256 needs a key at least as long as its 256-bit output (RFC 7518, section 3.2).
    private static final int MIN_KEY_BYTES = 32;

    private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);

    /** One bean, so the encoder and decoder share the same key (matters for the random fallback). */
    @Bean
    SecretKey jwtSigningKey(AuthProperties properties) {
        return signingKey(properties.jwtSecret());
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSigningKey));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSigningKey) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // Default validators check exp/nbf; the issuer check also rejects tokens minted for something else.
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    static SecretKey signingKey(String base64Secret) {
        if (base64Secret == null || base64Secret.isBlank()) {
            log.warn("tracewell.auth.jwt-secret is not set: using a random key, so logins end when the server "
                    + "restarts. Set TRACEWELL_JWT_SECRET outside local development.");
            byte[] random = new byte[MIN_KEY_BYTES];
            new SecureRandom().nextBytes(random);
            return new SecretKeySpec(random, "HmacSHA256");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Secret.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("tracewell.auth.jwt-secret must be base64 encoded", e);
        }
        if (bytes.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("tracewell.auth.jwt-secret must decode to at least " + MIN_KEY_BYTES
                    + " bytes, got " + bytes.length + ". Generate one with: openssl rand -base64 48");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
}
