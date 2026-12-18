package io.github.adicefo.tracewell.ingest;

import io.github.adicefo.tracewell.common.error.ProblemWriter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class IngestConfig {

    /**
     * Mapped to the ingest URL only. The default (lowest) order puts it after Spring Security's
     * filter chain, so the API key is checked before any body is read.
     */
    @Bean
    FilterRegistrationBean<IngestBodyLimitFilter> ingestBodyLimitFilter(IngestProperties properties,
                                                                        ProblemWriter problems) {
        var registration = new FilterRegistrationBean<>(
                new IngestBodyLimitFilter(properties.maxBodySize().toBytes(), problems));
        registration.addUrlPatterns("/api/ingest");
        return registration;
    }
}
