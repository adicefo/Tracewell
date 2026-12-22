package io.github.adicefo.tracewell.demo;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

class OrderSimulatorTest {

    private final Logger demoLogger = ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger("io.github.adicefo.tracewell.demo");
    // Captures the MDC when the event is logged (as the Tracewell appender does), not when the test reads it.
    private final ListAppender<ILoggingEvent> events = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            super.append(event);
        }
    };
    private final OrderSimulator simulator =
            new OrderSimulator(new InventoryService(), new PaymentService(), new DiscountService(), "http://localhost:8080");

    @BeforeEach
    void captureLogs() {
        events.start();
        demoLogger.addAppender(events);
        demoLogger.setLevel(Level.DEBUG);
        demoLogger.setAdditive(false);
    }

    @AfterEach
    void release() {
        demoLogger.detachAppender(events);
        demoLogger.setAdditive(true);
    }

    @Test
    void ordersProduceEveryLevelWithExceptionsAndOrderProperties() {
        // Random scenarios: 500 orders make missing any outcome practically impossible.
        for (int i = 0; i < 500; i++) {
            simulator.placeOrder();
        }

        List<ILoggingEvent> logged = events.list;
        assertThat(logged).extracting(ILoggingEvent::getLevel)
                .contains(Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR);
        assertThat(logged).filteredOn(event -> event.getLevel() == Level.ERROR)
                .allSatisfy(event -> assertThat(event.getThrowableProxy()).isNotNull())
                .extracting(event -> event.getThrowableProxy().getClassName())
                .contains(PaymentFailedException.class.getName(), NullPointerException.class.getName());
        assertThat(logged).allSatisfy(event -> assertThat(event.getMDCPropertyMap())
                .containsKeys("orderId", "customerId", "region"));
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void neverLogsTheApiKeyOnStartup() {
        simulator.started();

        assertThat(events.list).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage())
                        .isEqualTo("Demo shop started, sending logs to http://localhost:8080"));
    }
}
