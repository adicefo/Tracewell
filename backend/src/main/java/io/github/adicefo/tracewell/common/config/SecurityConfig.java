package io.github.adicefo.tracewell.common.config;

import io.github.adicefo.tracewell.apikey.ApiKeyAuthenticationFilter;
import io.github.adicefo.tracewell.apikey.ApiKeyAuthenticator;
import io.github.adicefo.tracewell.common.error.ProblemAuthenticationEntryPoint;
import io.github.adicefo.tracewell.common.error.ProblemWriter;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Stateless API security with two filter chains:
 * <ul>
 *   <li>{@code /api/ingest}: applications send {@code X-API-Key}; a JWT is not accepted there.</li>
 *   <li>everything else: the web UI sends {@code Authorization: Bearer <jwt>} on every request
 *   (token issued by {@code POST /api/auth/login}, validated by the JwtDecoder in {@code auth.JwtConfig}).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    /** Checked first; its {@code securityMatcher} keeps it to the ingestion endpoint only. */
    @Bean
    @Order(1)
    SecurityFilterChain ingestSecurity(HttpSecurity http, ApiKeyAuthenticator authenticator, ProblemWriter problems)
            throws Exception {
        http
                .securityMatcher("/api/ingest")
                // API keys travel in a header the browser never adds on its own, so there is nothing for CSRF to forge.
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new ApiKeyAuthenticationFilter(authenticator), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request, response, ex) -> {
                    // No standard scheme exists for API keys; this names the header the client must send.
                    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "ApiKey header=\"X-API-Key\"");
                    // One message for missing, unknown and revoked keys: no hints for someone guessing keys.
                    problems.write(request, response, HttpStatus.UNAUTHORIZED, "Missing or invalid API key");
                }));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiSecurity(HttpSecurity http, ProblemAuthenticationEntryPoint entryPoint) throws Exception {
        http
                // Tokens travel in a header, never in cookies, so the browser can't attach them
                // to a forged cross-site request: CSRF protection has nothing to protect.
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login").permitAll()
                        // Lets Spring Boot's error page render instead of turning every error into a 401.
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(entryPoint));
        return http.build();
    }

    /** Stores hashes as {@code {bcrypt}...}, so a later switch to Argon2 still verifies old hashes. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** No origins configured means no CORS headers at all: browsers then allow same-origin calls only. */
    @Bean
    CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (!properties.allowedOrigins().isEmpty()) {
            CorsConfiguration config = new CorsConfiguration();
            config.setAllowedOrigins(properties.allowedOrigins());
            config.setAllowedMethods(List.of("GET", "POST", "DELETE", "OPTIONS"));
            config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-API-Key"));
            config.setExposedHeaders(List.of("Location", "Retry-After"));
            config.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/**", config);
        }
        return source;
    }
}
