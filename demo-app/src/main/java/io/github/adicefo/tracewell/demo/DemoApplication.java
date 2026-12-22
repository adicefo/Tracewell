package io.github.adicefo.tracewell.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A pretend web shop that places an order every few seconds and logs what happens: INFO for the
 * normal path, DEBUG details, WARN for slow payments and low stock, ERROR with exceptions for failures.
 * The Tracewell appender (logback-spring.xml) ships it all to Tracewell.
 */
@SpringBootApplication
@EnableScheduling
public class DemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }
}
