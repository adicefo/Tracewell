package io.github.adicefo.tracewell.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on {@code @Scheduled} (used by the retention job); Spring Boot provides the scheduler thread. */
@Configuration
@EnableScheduling
class SchedulingConfig {
}
