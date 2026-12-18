package io.github.adicefo.tracewell.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

class CorsConfigTest {

    private final MockHttpServletRequest apiRequest = new MockHttpServletRequest("GET", "/api/projects");

    @Test
    void noOriginsConfiguredMeansNoCors() {
        CorsConfigurationSource source = new SecurityConfig().corsConfigurationSource(new CorsProperties(null));

        assertThat(source.getCorsConfiguration(apiRequest)).isNull();
    }

    @Test
    void allowsOnlyConfiguredOrigins() {
        CorsConfigurationSource source = new SecurityConfig()
                .corsConfigurationSource(new CorsProperties(List.of(" https://logs.example.com ", "")));

        CorsConfiguration config = source.getCorsConfiguration(apiRequest);
        assertThat(config).isNotNull();
        assertThat(config.getAllowedOrigins()).containsExactly("https://logs.example.com");
        assertThat(config.checkOrigin("https://logs.example.com")).isEqualTo("https://logs.example.com");
        assertThat(config.checkOrigin("https://evil.example.com")).isNull();
    }

    @Test
    void rejectsWildcardOrigin() {
        assertThatThrownBy(() -> new CorsProperties(List.of("*")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
