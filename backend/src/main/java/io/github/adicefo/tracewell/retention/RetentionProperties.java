package io.github.adicefo.tracewell.retention;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code tracewell.retention.*}: how long log entries are kept.
 *
 * @param days      entries received more than this many days ago are deleted; {@code 0} keeps everything
 * @param interval  time between two runs (the first run starts a minute after startup)
 * @param batchSize rows deleted per statement, so no single delete holds locks or bloats WAL for long
 */
@ConfigurationProperties("tracewell.retention")
public record RetentionProperties(
        @DefaultValue("30") int days,
        @DefaultValue("1h") Duration interval,
        @DefaultValue("10000") int batchSize) {

    public RetentionProperties {
        if (days < 0) {
            throw new IllegalArgumentException("tracewell.retention.days must be 0 (keep forever) or more");
        }
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("tracewell.retention.interval must be positive");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("tracewell.retention.batch-size must be positive");
        }
    }

    boolean enabled() {
        return days > 0;
    }
}
