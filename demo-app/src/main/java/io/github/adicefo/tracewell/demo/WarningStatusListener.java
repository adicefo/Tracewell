package io.github.adicefo.tracewell.demo;

import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.status.StatusListener;

/**
 * Prints Logback's own warnings and errors to stderr, which is where the Tracewell appender reports
 * problems (server unreachable, key refused, events dropped). Logback's built-in console listeners
 * would also print every informational configuration message; this one skips those.
 * Registered in logback-spring.xml.
 */
public class WarningStatusListener implements StatusListener {

    @Override
    public void addStatusEvent(Status status) {
        if (status.getLevel() >= Status.WARN) {
            System.err.println("[logback] " + status);
        }
    }
}
