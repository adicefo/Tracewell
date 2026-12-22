package io.github.adicefo.tracewell.demo;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.Appender;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Checks the logback-spring.xml wiring: the appender gets its settings from application.yml.
 * Each context is closed after its test because Spring Boot configures Logback only once per JVM
 * until the context that did it is closed.
 */
class DemoApplicationTest {

    private static Appender<?> tracewellAppender() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        return context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("TRACEWELL");
    }

    @Nested
    @DirtiesContext
    // keep-alive off: a test must not leave a thread behind that keeps the JVM running.
    @SpringBootTest(properties = {"spring.main.keep-alive=false", "tracewell.demo.interval=1h",
            "tracewell.api-key=tw_not-a-real-key", "tracewell.url=http://localhost:1"})
    class WithApiKey {

        @Test
        void startsTheTracewellAppenderWithTheConfiguredKey() {
            assertThat(tracewellAppender()).isNotNull();
            assertThat(tracewellAppender().isStarted()).isTrue();
        }
    }

    @Nested
    @DirtiesContext
    @SpringBootTest(properties = {"spring.main.keep-alive=false", "tracewell.demo.interval=1h", "tracewell.api-key="})
    class WithoutApiKey {

        @Test
        void startsAnywayWithTheAppenderDisabled() {
            assertThat(tracewellAppender()).isNotNull();
            assertThat(tracewellAppender().isStarted()).isFalse();
        }
    }
}
