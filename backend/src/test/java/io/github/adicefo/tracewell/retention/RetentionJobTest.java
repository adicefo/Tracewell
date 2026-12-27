package io.github.adicefo.tracewell.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.adicefo.tracewell.TestcontainersConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class RetentionJobTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    @Autowired
    JdbcTemplate jdbc;

    UUID projectA;
    UUID projectB;

    @BeforeEach
    void createProjects() {
        UUID owner = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash) VALUES ('owner@example.com', 'hash') RETURNING id", UUID.class);
        projectA = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'a') RETURNING id", UUID.class, owner);
        projectB = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'b') RETURNING id", UUID.class, owner);
    }

    @Test
    void deletesEntriesReceivedBeforeTheCutoffInEveryProjectAndKeepsTheRest() {
        insert(projectA, "a-old", NOW.minus(Duration.ofDays(31)), NOW);
        insert(projectB, "b-old", NOW.minus(Duration.ofDays(45)), NOW);
        insert(projectA, "a-new", NOW.minus(Duration.ofDays(29)), NOW);
        insert(projectB, "b-new", NOW.minus(Duration.ofHours(1)), NOW);

        long deleted = job(30, 10_000).deleteExpired(NOW);

        assertThat(deleted).isEqualTo(2);
        assertThat(messages()).containsExactlyInAnyOrder("a-new", "b-new");
    }

    @Test
    void goesByReceiveTimeNotTheClientReportedTimestamp() {
        // A client with a clock years behind must not get its fresh entries deleted at once...
        insert(projectA, "fresh, wrong client clock", NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofDays(3650)));
        // ...and one with a clock in the future must not keep entries forever.
        insert(projectA, "old, future client clock", NOW.minus(Duration.ofDays(60)), NOW.plus(Duration.ofDays(3650)));

        job(30, 10_000).deleteExpired(NOW);

        assertThat(messages()).containsExactly("fresh, wrong client clock");
    }

    @Test
    void deletesAllExpiredEntriesInSeveralBatches() {
        for (int i = 0; i < 7; i++) {
            insert(projectA, "old " + i, NOW.minus(Duration.ofDays(40)), NOW);
        }
        insert(projectA, "new", NOW, NOW);

        long deleted = job(30, 3).deleteExpired(NOW);

        assertThat(deleted).isEqualTo(7);
        assertThat(messages()).containsExactly("new");
    }

    @Test
    void zeroDaysKeepsEverything() {
        insert(projectA, "ancient", NOW.minus(Duration.ofDays(5000)), NOW);

        assertThat(job(0, 10_000).deleteExpired(NOW)).isZero();
        assertThat(messages()).containsExactly("ancient");
    }

    @Test
    void deletesErrorGroupsWithoutEntriesAndKeepsTheOthers() {
        String expired = "a".repeat(64);
        String partlyExpired = "b".repeat(64);
        String neverWritten = "c".repeat(64);
        insertGroup(projectA, expired, NOW.minus(Duration.ofDays(40)));
        insertGroup(projectA, partlyExpired, NOW.minus(Duration.ofDays(40)));
        // No entries (yet), but seen recently: the writer may be updating it right now, so it stays.
        insertGroup(projectB, neverWritten, NOW.minus(Duration.ofHours(1)));
        insertError(projectA, expired, NOW.minus(Duration.ofDays(40)));
        insertError(projectA, partlyExpired, NOW.minus(Duration.ofDays(40)));
        insertError(projectA, partlyExpired, NOW.minus(Duration.ofDays(1)));

        job(30, 10_000).deleteExpired(NOW);

        assertThat(jdbc.queryForList("SELECT fingerprint FROM error_groups", String.class))
                .containsExactlyInAnyOrder(partlyExpired, neverWritten);
    }

    @Test
    void zeroDaysKeepsErrorGroupsToo() {
        insertGroup(projectA, "a".repeat(64), NOW.minus(Duration.ofDays(5000)));

        job(0, 10_000).deleteExpired(NOW);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM error_groups", Long.class)).isEqualTo(1);
    }

    @Test
    void emptyGroupCheckUsesTheFingerprintIndex() {
        jdbc.execute("SET LOCAL enable_seqscan = off");

        List<String> plan = jdbc.queryForList("""
                EXPLAIN DELETE FROM error_groups g
                WHERE g.last_seen < now()
                  AND NOT EXISTS (SELECT 1 FROM log_entries e
                                  WHERE e.project_id = g.project_id AND e.fingerprint = g.fingerprint)
                """, String.class);

        assertThat(String.join("\n", plan)).contains("ix_log_entries_project_fingerprint_time");
    }

    @Test
    void deleteFindsOldRowsThroughTheReceivedAtIndex() {
        jdbc.execute("SET LOCAL enable_seqscan = off");

        List<String> plan = jdbc.queryForList("""
                EXPLAIN DELETE FROM log_entries
                WHERE id IN (SELECT id FROM log_entries WHERE received_at < now() LIMIT 10000)
                """, String.class);

        assertThat(String.join("\n", plan)).contains("ix_log_entries_received_at");
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatThrownBy(() -> new RetentionProperties(-1, Duration.ofHours(1), 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetentionProperties(30, Duration.ZERO, 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetentionProperties(30, Duration.ofHours(1), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RetentionJob job(int days, int batchSize) {
        return new RetentionJob(jdbc, new RetentionProperties(days, Duration.ofHours(1), batchSize));
    }

    private void insert(UUID projectId, String message, Instant receivedAt, Instant timestamp) {
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", received_at, level, message)
                VALUES (?, ?, ?, 'INFO', ?)
                """, projectId, timestamp.atOffset(ZoneOffset.UTC), receivedAt.atOffset(ZoneOffset.UTC), message);
    }

    private void insertError(UUID projectId, String fingerprint, Instant receivedAt) {
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", received_at, level, message, fingerprint)
                VALUES (?, ?, ?, 'ERROR', 'boom', ?)
                """, projectId, receivedAt.atOffset(ZoneOffset.UTC), receivedAt.atOffset(ZoneOffset.UTC), fingerprint);
    }

    private void insertGroup(UUID projectId, String fingerprint, Instant lastSeen) {
        jdbc.update("""
                INSERT INTO error_groups (project_id, fingerprint, title, first_seen, last_seen, occurrence_count)
                VALUES (?, ?, 'boom', ?, ?, 1)
                """, projectId, fingerprint, lastSeen.atOffset(ZoneOffset.UTC), lastSeen.atOffset(ZoneOffset.UTC));
    }

    private List<String> messages() {
        return jdbc.queryForList("SELECT message FROM log_entries", String.class);
    }
}
