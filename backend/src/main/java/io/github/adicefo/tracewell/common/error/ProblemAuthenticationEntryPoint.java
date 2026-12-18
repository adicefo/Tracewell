package io.github.adicefo.tracewell.common.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * 401 responses for missing or invalid tokens. Spring Security answers these in a filter, before
 * Spring MVC and {@link ApiExceptionHandler} run, so the problem body has to be written here.
 */
@Component
public class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ProblemWriter problems;

    public ProblemAuthenticationEntryPoint(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        // RFC 6750: plain "Bearer" when no token was sent, error="invalid_token" when one was rejected.
        // Written by hand because Spring's BearerTokenAuthenticationEntryPoint also advertises an
        // OAuth metadata endpoint that this API doesn't serve.
        boolean tokenRejected = ex instanceof OAuth2AuthenticationException;
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, tokenRejected ? "Bearer error=\"invalid_token\"" : "Bearer");
        // Same text for "no token", "expired" and "bad signature": the client's fix is always to log in again.
        problems.write(request, response, HttpStatus.UNAUTHORIZED, "Missing or invalid access token");
    }
}
