package io.github.adicefo.tracewell.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code tracewell.auth.*}.
 *
 * @param jwtSecret base64 HMAC key (at least 32 bytes decoded); blank means "generate one at startup"
 * @param jwtTtl    lifetime of a login token
 */
@ConfigurationProperties("tracewell.auth")
public record AuthProperties(String jwtSecret, @DefaultValue("1h") Duration jwtTtl) {

    public AuthProperties {
        if (jwtTtl.isNegative() || jwtTtl.isZero()) {
            throw new IllegalArgumentException("tracewell.auth.jwt-ttl must be positive");
        }
    }
}
