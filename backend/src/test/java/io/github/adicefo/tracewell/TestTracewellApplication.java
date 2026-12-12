package io.github.adicefo.tracewell;

import org.springframework.boot.SpringApplication;

/**
 * Runs the backend against a throwaway Testcontainers PostgreSQL, for when Docker Compose isn't running.
 * Start it from the IDE, or with {@code ./mvnw -pl backend spring-boot:test-run}.
 */
public class TestTracewellApplication {

    public static void main(String[] args) {
        SpringApplication.from(TracewellApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
