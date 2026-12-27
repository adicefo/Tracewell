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
 * (server time) rather than the client-reported {@code timestamp}, and then the error groups that have
 * no entries left.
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

    // A group with no entries left would only lead to an empty drill-down. The NOT EXISTS probe uses
    // ix_log_entries_project_fingerprint_time. The last_seen condition keeps a group that the batch writer
    // updates at the same moment: PostgreSQL re-checks it against the updated row before deleting.
    private static final String DELETE_EMPTY_GROUPS_SQL = """
            DELETE FROM error_groups g
            WHERE g.last_seen < ?
              AND NOT EXISTS (SELECT 1 FROM log_entries e
                              WHERE e.project_id = g.project_id AND e.fingerprint = g.fingerprint)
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

    /** @return how many entries were deleted (groups are not counted); 0 when retention is disabled */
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
        // Few rows (one per distinct error), so one statement is enough. Also runs when no entries were
        // deleted this time, to finish what an interrupted or failed earlier run left.
        int groups = jdbc.update(DELETE_EMPTY_GROUPS_SQL, Timestamp.from(cutoff));
        if (total > 0 || groups > 0) {
            log.info("Retention deleted {} log entries received before {} and {} empty error groups",
                    total, cutoff, groups);
        }
        return total;
    }
}
