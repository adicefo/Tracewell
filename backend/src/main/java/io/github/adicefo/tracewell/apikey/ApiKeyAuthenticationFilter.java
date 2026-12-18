package io.github.adicefo.tracewell.apikey;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates ingestion requests by their {@code X-API-Key} header. It only sets the security
 * context on success; a missing or bad key leaves the request anonymous, and the security chain's
 * entry point answers 401. Not a {@code @Component}: it belongs to the ingestion filter chain only
 * (see {@code SecurityConfig}), and as a bean Spring Boot would also register it for every URL.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";

    private final ApiKeyAuthenticator authenticator;

    public ApiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        if (presented != null) {
            authenticator.authenticate(presented.trim()).ifPresent(key -> {
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(new ApiKeyAuthentication(key));
                SecurityContextHolder.setContext(context);
            });
        }
        chain.doFilter(request, response);
    }

    /** Never holds the key itself, so it can't leak through the security context or a log line. */
    static final class ApiKeyAuthentication extends AbstractAuthenticationToken {

        private final AuthenticatedApiKey key;

        ApiKeyAuthentication(AuthenticatedApiKey key) {
            super(List.of());
            this.key = key;
            setAuthenticated(true);
        }

        @Override
        public Object getCredentials() {
            return null;
        }

        @Override
        public AuthenticatedApiKey getPrincipal() {
            return key;
        }
    }
}
