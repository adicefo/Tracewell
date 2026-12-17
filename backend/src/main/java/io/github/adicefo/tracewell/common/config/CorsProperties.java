package io.github.adicefo.tracewell.common.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code tracewell.cors.*}: browser origins allowed to call the API from another origin. */
@ConfigurationProperties("tracewell.cors")
public record CorsProperties(List<String> allowedOrigins) {

    public CorsProperties {
        allowedOrigins = allowedOrigins == null
                ? List.of()
                : allowedOrigins.stream().map(String::trim).filter(origin -> !origin.isEmpty()).toList();
        // Fail at startup rather than silently allowing every website to call the API.
        if (allowedOrigins.contains("*")) {
            throw new IllegalArgumentException("tracewell.cors.allowed-origins must list explicit origins, not '*'");
        }
    }
}
