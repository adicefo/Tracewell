package io.github.adicefo.tracewell.auth;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Reads the signed-in user's id from a validated token (controllers get it via {@code @AuthenticationPrincipal}). */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static UUID id(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
