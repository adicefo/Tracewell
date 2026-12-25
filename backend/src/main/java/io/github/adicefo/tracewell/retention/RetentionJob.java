package io.github.adicefo.tracewell.retention;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes log entries older than {@code tracewell.retention.days}, measured by {@code received_at}
 * (server time) rather than the client-reported {@code timestamp}.
 */
@Component
public class RetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

    // Batches, each committed on its own, so a big backlog (first run, or after lowering `days`) never
    // becomes one long transaction that blocks autovacuum and holds row locks the batch writer may need.
    private static final String DELETE_BATCH_SQL = """
            DELETE FROM log_entries
            WHERE id IN (SELECT id FROM log_entries WHERE received_at < ? LIMIT ?)
            """;

    private final JdbcTemplate jdbc;
    private final RetentionProperties properties;

    public RetentionJob(JdbcTemplate jdbc, RetentionProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Scheduled(initialDelayString = "${tracewell.retention.initial-delay:1m}",
               fixedDelayString = "${tracewell.retention.interval:1h}")
    void run() {
        if (!properties.enabled()) {
            return;
        }
        try {
            deleteExpired(Instant.now());
        } catch (DataAccessException ex) {
            // Nothing is lost by failing: the next run deletes the same rows. Type only, like the batch writer.
            log.warn("Retention run failed ({}); will retry in {}", ex.getMostSpecificCause().getClass().getSimpleName(),
                    properties.interval());
        }
    }

    /** @return how many entries were deleted; 0 when retention is disabled */
    public long deleteExpired(Instant now) {
        if (!properties.enabled()) {
            return 0;
        }
        Instant cutoff = now.minus(Duration.ofDays(properties.days()));
        long total = 0;
        int deleted;
        do {
            deleted = jdbc.update(DELETE_BATCH_SQL, Timestamp.from(cutoff), properties.batchSize());
            total += deleted;
        } while (deleted == properties.batchSize() && !Thread.currentThread().isInterrupted());
        if (total > 0) {
            log.info("Retention deleted {} log entries received before {}", total, cutoff);
        }
        return total;
    }
}
