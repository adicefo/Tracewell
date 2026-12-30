package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.adicefo.tracewell.ApiTestSupport;
import io.github.adicefo.tracewell.errorgroup.ErrorFingerprint;
import io.github.adicefo.tracewell.errorgroup.ErrorGroupRepository;
import io.github.adicefo.tracewell.livetail.LiveTailBroker;
import io.github.adicefo.tracewell.livetail.LiveTailProperties;
import io.github.adicefo.tracewell.query.LogEntry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;

/**
 * A writer of its own (next to the application's), so each test controls exactly what is in one batch.
 * Not in a test transaction: the writer commits on its own thread.
 */
class LogBatchWriterTest extends ApiTestSupport {

    private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    ErrorGroupRepository errorGroups;

    UUID projectId;

    /** What the writer handed to the live tail, as (project, entry). */
    final List<Map.Entry<UUID, LogEntry>> published = new ArrayList<>();

    LiveTailBroker liveTail = new LiveTailBroker(liveTailProperties()) {
        @Override
        public void publish(UUID project, LogEntry entry) {
            published.add(Map.entry(project, entry));
        }
    };

    @BeforeEach
    void createProject() {
        UUID owner = jdbc.queryForObject("INSERT INTO users (email, password_hash) VALUES (?, 'hash') RETURNING id",
                UUID.class, uniqueEmail());
        projectId = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'app') RETURNING id", UUID.class, owner);
    }

    @Test
    void writesFingerprintsAndCountsEachGroupOnce() {
        write(List.of(
                entry(projectId, "ERROR", "npe 1", "com.shop.Npe", NOON),
                entry(projectId, "ERROR", "npe 2", "com.shop.Npe", NOON.plusSeconds(5)),
                entry(projectId, "FATAL", "npe 3", "com.shop.Npe", NOON.minusSeconds(5)),
                entry(projectId, "ERROR", "other", "com.shop.Other", NOON),
                entry(projectId, "INFO", "fine", null, NOON)));

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM log_entries WHERE project_id = ? AND fingerprint IS NOT NULL", Long.class, projectId))
                .isEqualTo(4);
        List<Map<String, Object>> groups = groups();
        assertThat(groups).extracting(g -> g.get("title"), g -> g.get("occurrence_count"))
                .containsExactlyInAnyOrder(
                        tuple("Npe in Shop.pay", 3L),
                        tuple("Other in Shop.pay", 1L));
    }

    @Test
    void entriesTheDatabaseRejectsAreNotCounted() {
        UUID deletedProject = UUID.randomUUID();
        // The unknown project fails the batch (foreign key), so the writer retries row by row.
        write(List.of(
                entry(projectId, "ERROR", "kept 1", "com.shop.Npe", NOON),
                entry(deletedProject, "ERROR", "dropped", "com.shop.Npe", NOON),
                entry(projectId, "ERROR", "kept 2", "com.shop.Npe", NOON.plusSeconds(1))));

        assertThat(jdbc.queryForList("SELECT message FROM log_entries WHERE project_id = ? ORDER BY message",
                String.class, projectId)).containsExactly("kept 1", "kept 2");
        assertThat(groups()).extracting(g -> g.get("occurrence_count")).containsExactly(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM error_groups WHERE project_id = ?", Long.class,
                deletedProject)).isZero();
    }

    @Test
    void sameFingerprintInTwoProjectsOfOneBatchIsCountedPerProject() {
        UUID owner = jdbc.queryForObject("INSERT INTO users (email, password_hash) VALUES (?, 'hash') RETURNING id",
                UUID.class, uniqueEmail());
        UUID otherProject = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'other') RETURNING id", UUID.class, owner);

        write(List.of(
                entry(projectId, "ERROR", "npe", "com.shop.Npe", NOON),
                entry(otherProject, "ERROR", "npe", "com.shop.Npe", NOON),
                entry(otherProject, "ERROR", "npe", "com.shop.Npe", NOON.plusSeconds(1))));

        assertThat(groups()).extracting(g -> g.get("occurrence_count")).containsExactly(1L);
        assertThat(jdbc.queryForObject("SELECT occurrence_count FROM error_groups WHERE project_id = ?", Long.class,
                otherProject)).isEqualTo(2L);
    }

    @Test
    void publishesWrittenEntriesWithTheirStoredIdsAndTimestamps() {
        // Nanoseconds: PostgreSQL keeps microseconds, and the live tail must show what the explorer shows.
        Instant timestamp = Instant.parse("2026-01-01T12:00:00.123456789Z");
        write(List.of(
                entry(projectId, "INFO", "first", null, timestamp),
                entry(projectId, "ERROR", "second", "com.shop.Npe", NOON)));

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, message FROM log_entries WHERE project_id = ? ORDER BY id", projectId);
        assertThat(published).extracting(Map.Entry::getKey).containsOnly(projectId);
        assertThat(published).extracting(p -> p.getValue().id(), p -> p.getValue().message())
                .containsExactly(
                        tuple(rows.get(0).get("id"), "first"),
                        tuple(rows.get(1).get("id"), "second"));
        LogEntry first = published.getFirst().getValue();
        assertThat(first.timestamp()).isEqualTo(Instant.parse("2026-01-01T12:00:00.123457Z"));
        assertThat(first.receivedAt()).isNotNull();
        assertThat(first.properties()).isEqualTo("{}");
    }

    @Test
    void rowByRowFallbackPublishesOnlyWhatWasWritten() {
        write(List.of(
                entry(projectId, "INFO", "kept", null, NOON),
                entry(UUID.randomUUID(), "INFO", "dropped", null, NOON)));

        assertThat(published).extracting(p -> p.getValue().message()).containsExactly("kept");
    }

    @Test
    void aFailingLiveTailDoesNotStopTheWrite() {
        liveTail = new LiveTailBroker(liveTailProperties()) {
            @Override
            public void publish(UUID project, LogEntry entry) {
                throw new IllegalStateException("broken");
            }
        };

        write(List.of(entry(projectId, "INFO", "one", null, NOON), entry(projectId, "INFO", "two", null, NOON)));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?", Long.class, projectId))
                .isEqualTo(2);
    }

    private static LiveTailProperties liveTailProperties() {
        return new LiveTailProperties(500, Duration.ofSeconds(15), 5, 100);
    }

    /** Stopping the writer drains the queue, so everything is written when this returns. */
    private void write(List<PendingLogEntry> batch) {
        LogEntryQueue queue = new LogEntryQueue(batch.size());
        LogBatchWriter writer = new LogBatchWriter(queue, jdbc, transaction, errorGroups, liveTail, new IngestProperties(
                DataSize.ofMegabytes(1), 500, 32768, 65536, 20, 500, batch.size(),
                Duration.ofMinutes(1), new IngestProperties.RateLimit(100, 20, Duration.ofSeconds(1))));
        assertThat(queue.offerAll(batch)).isTrue();
        writer.start();
        writer.stop();
    }

    private List<Map<String, Object>> groups() {
        return jdbc.queryForList("SELECT title, occurrence_count FROM error_groups WHERE project_id = ?", projectId);
    }

    private static PendingLogEntry entry(UUID project, String level, String message, String exceptionClass,
                                         Instant timestamp) {
        String stackTrace = exceptionClass == null ? null : exceptionClass + "\n\tat com.shop.Shop.pay(Shop.java:1)";
        return new PendingLogEntry(project, timestamp, Instant.now(), level, null, null, message, exceptionClass,
                stackTrace, "{}", ErrorFingerprint.of(level, message, exceptionClass, stackTrace).orElse(null));
    }
}
