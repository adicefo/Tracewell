package io.github.adicefo.tracewell.common.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 401 responses for missing or invalid tokens. Spring Security answers these in a filter, before
 * Spring MVC and {@link ApiExceptionHandler} run, so the problem body has to be written here.
 */
@Component
public class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper mapper;

    public ProblemAuthenticationEntryPoint(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        // RFC 6750: plain "Bearer" when no token was sent, error="invalid_token" when one was rejected.
        // Written by hand because Spring's BearerTokenAuthenticationEntryPoint also advertises an
        // OAuth metadata endpoint that this API doesn't serve.
        boolean tokenRejected = ex instanceof OAuth2AuthenticationException;
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, tokenRejected ? "Bearer error=\"invalid_token\"" : "Bearer");
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);

        // Same shape as the problem details Spring MVC writes for every other error.
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("title", HttpStatus.UNAUTHORIZED.getReasonPhrase());
        problem.put("status", HttpStatus.UNAUTHORIZED.value());
        // Same text for "no token", "expired" and "bad signature": the client's fix is always to log in again.
        problem.put("detail", "Missing or invalid access token");
        problem.put("instance", request.getRequestURI());
        mapper.writeValue(response.getOutputStream(), problem);
    }
}
