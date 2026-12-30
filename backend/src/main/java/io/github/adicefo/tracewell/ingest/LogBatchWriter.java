package io.github.adicefo.tracewell.ingest;

import io.github.adicefo.tracewell.errorgroup.ErrorGroupRepository;
import io.github.adicefo.tracewell.errorgroup.ErrorGroupRepository.Occurrence;
import io.github.adicefo.tracewell.livetail.LiveTailBroker;
import io.github.adicefo.tracewell.query.LogEntry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One background thread that moves entries from {@link LogEntryQueue} into {@code log_entries}:
 * a multi-row batch insert as soon as {@code flush-size} entries are waiting, or {@code flush-interval}
 * after the oldest one arrived, whichever comes first. Entries with a fingerprint are counted into their
 * error groups in the same transaction. After the commit, the written entries go to the live tail.
 */
@Component
class LogBatchWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LogBatchWriter.class);

    private static final String INSERT_SQL = """
            INSERT INTO log_entries (project_id, "timestamp", received_at, level, service, logger, message,
                                     exception_class, stack_trace, properties, fingerprint)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            """;

    // Returned for the live tail: the id, and both timestamps as stored (PostgreSQL keeps microseconds only).
    private static final String[] RETURNED_COLUMNS = {"id", "timestamp", "received_at"};

    // Upper bound for one blocking wait, so a stop request is noticed quickly even with a long flush interval.
    private static final long MAX_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(200);
    private static final long STOP_TIMEOUT_MILLIS = 30_000;

    private final LogEntryQueue queue;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ErrorGroupRepository errorGroups;
    private final LiveTailBroker liveTail;
    private final int flushSize;
    private final long flushIntervalNanos;

    private volatile boolean stopping;
    private volatile Thread thread;

    LogBatchWriter(LogEntryQueue queue, JdbcTemplate jdbc, TransactionTemplate transaction,
                   ErrorGroupRepository errorGroups, LiveTailBroker liveTail, IngestProperties properties) {
        this.queue = queue;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.errorGroups = errorGroups;
        this.liveTail = liveTail;
        this.flushSize = properties.flushSize();
        this.flushIntervalNanos = properties.flushInterval().toNanos();
    }

    /**
     * Starts before and stops after the web server (which runs in phase {@code DEFAULT_PHASE - 1024}):
     * on shutdown, requests stop arriving first, then this writer empties the queue.
     */
    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE - 4096;
    }

    @Override
    public void start() {
        stopping = false;
        thread = Thread.ofPlatform().name("tracewell-log-writer").daemon().start(this::run);
    }

    /** Lets the thread write whatever is still queued (graceful shutdown loses nothing; a crash does). */
    @Override
    public void stop() {
        Thread current = thread;
        if (current == null) {
            return;
        }
        stopping = true;
        try {
            current.join(STOP_TIMEOUT_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (current.isAlive()) {
            log.warn("Log writer did not finish within {} ms; queued entries may be lost", STOP_TIMEOUT_MILLIS);
        }
        thread = null;
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }

    private void run() {
        List<PendingLogEntry> batch = new ArrayList<>(flushSize);
        try {
            while (!stopping) {
                collect(batch);
                flush(batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // Shutting down: write the rest without waiting for full batches.
        do {
            queue.drainTo(batch, flushSize - batch.size());
            flush(batch);
        } while (!queue.isEmpty());
    }

    /** Fills {@code batch} until it holds {@code flushSize} entries or the oldest one has waited the interval. */
    private void collect(List<PendingLogEntry> batch) throws InterruptedException {
        PendingLogEntry first = queue.poll(MAX_WAIT_NANOS, TimeUnit.NANOSECONDS);
        if (first == null) {
            return;
        }
        batch.add(first);
        long deadline = System.nanoTime() + flushIntervalNanos;
        while (batch.size() < flushSize && !stopping) {
            queue.drainTo(batch, flushSize - batch.size());
            long remaining = deadline - System.nanoTime();
            if (batch.size() >= flushSize || remaining <= 0) {
                return;
            }
            PendingLogEntry next = queue.poll(Math.min(remaining, MAX_WAIT_NANOS), TimeUnit.NANOSECONDS);
            if (next != null) {
                batch.add(next);
            }
        }
    }

    /**
     * Never throws: the thread must survive database problems. Log content is never logged, because it
     * may hold personal data (PostgreSQL batch errors echo the inserted values, so not even the exception).
     */
    private void flush(List<PendingLogEntry> batch) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            // One transaction, so a failed batch leaves no partial rows (or group counts) behind for the
            // fallback to duplicate.
            KeyHolder written = new GeneratedKeyHolder();
            transaction.executeWithoutResult(status -> {
                jdbc.batchUpdate(LogBatchWriter::prepareInsert, new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        bind(ps, batch.get(i));
                    }

                    @Override
                    public int getBatchSize() {
                        return batch.size();
                    }
                }, written);
                errorGroups.record(occurrences(batch));
            });
            publish(batch, written.getKeyList());
        } catch (DataAccessException ex) {
            if (isDatabaseUnavailable(ex)) {
                log.error("Dropped {} log entries: database unavailable ({})", batch.size(), describe(ex));
            } else {
                insertOneByOne(batch, ex);
            }
        } catch (RuntimeException ex) {
            log.error("Dropped {} log entries: unexpected {}", batch.size(), ex.getClass().getName());
        } finally {
            queue.release(batch.size());
            batch.clear();
        }
    }

    /**
     * A data error (for example a project deleted while its entries were queued) fails the whole batch.
     * Retrying row by row keeps one bad entry from taking the other projects' entries down with it.
     */
    private void insertOneByOne(List<PendingLogEntry> batch, DataAccessException batchError) {
        int dropped = 0;
        for (PendingLogEntry entry : batch) {
            try {
                // Entry and its group count together: a group never counts an entry that was dropped.
                KeyHolder written = new GeneratedKeyHolder();
                transaction.executeWithoutResult(status -> {
                    jdbc.update(connection -> {
                        PreparedStatement ps = prepareInsert(connection);
                        bind(ps, entry);
                        return ps;
                    }, written);
                    errorGroups.record(occurrences(List.of(entry)));
                });
                publish(List.of(entry), written.getKeyList());
            } catch (DataAccessException ex) {
                dropped++;
            }
        }
        if (dropped > 0) {
            log.warn("Dropped {} of {} log entries that the database rejected ({})",
                    dropped, batch.size(), describe(batchError));
        }
    }

    /**
     * The live tail must never cost the database write, so a failure here is only logged. The returned rows
     * come back in insert order (one per entry).
     */
    private void publish(List<PendingLogEntry> entries, List<Map<String, Object>> rows) {
        try {
            for (int i = 0; i < entries.size(); i++) {
                PendingLogEntry entry = entries.get(i);
                liveTail.publish(entry.projectId(), toLogEntry(entry, rows.get(i)));
            }
        } catch (RuntimeException ex) {
            log.warn("Live tail skipped {} written log entries: {}", entries.size(), ex.getClass().getName());
        }
    }

    private static LogEntry toLogEntry(PendingLogEntry entry, Map<String, Object> row) {
        return new LogEntry(((Number) row.get("id")).longValue(), instant(row.get("timestamp")),
                instant(row.get("received_at")), entry.level(), entry.service(), entry.logger(), entry.message(),
                entry.exceptionClass(), entry.stackTrace(), entry.propertiesJson());
    }

    // The driver returns timestamptz as java.sql.Timestamp when it is read back without a target type.
    private static Instant instant(Object value) {
        return value instanceof OffsetDateTime odt ? odt.toInstant() : ((Timestamp) value).toInstant();
    }

    private static PreparedStatement prepareInsert(Connection connection) throws SQLException {
        return connection.prepareStatement(INSERT_SQL, RETURNED_COLUMNS);
    }

    private static List<Occurrence> occurrences(List<PendingLogEntry> entries) {
        return entries.stream()
                .filter(entry -> entry.fingerprint() != null)
                .map(entry -> new Occurrence(entry.projectId(), entry.fingerprint(), entry.timestamp()))
                .toList();
    }

    private static boolean isDatabaseUnavailable(DataAccessException ex) {
        return ex instanceof DataAccessResourceFailureException || ex instanceof TransientDataAccessException;
    }

    /** Exception type and SQLState only: the message itself may contain log content. */
    private static String describe(DataAccessException ex) {
        Throwable cause = ex.getMostSpecificCause();
        String sqlState = cause instanceof SQLException sql ? ", SQLState " + sql.getSQLState() : "";
        return cause.getClass().getSimpleName() + sqlState;
    }

    private static void bind(PreparedStatement ps, PendingLogEntry entry) throws SQLException {
        ps.setObject(1, entry.projectId());
        ps.setObject(2, utc(entry.timestamp()));
        ps.setObject(3, utc(entry.receivedAt()));
        ps.setString(4, entry.level());
        setNullableString(ps, 5, entry.service());
        setNullableString(ps, 6, entry.logger());
        ps.setString(7, entry.message());
        setNullableString(ps, 8, entry.exceptionClass());
        setNullableString(ps, 9, entry.stackTrace());
        ps.setString(10, entry.propertiesJson());
        setNullableString(ps, 11, entry.fingerprint() != null ? entry.fingerprint().hash() : null);
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    // The PostgreSQL driver maps OffsetDateTime (not Instant) to timestamptz.
    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
