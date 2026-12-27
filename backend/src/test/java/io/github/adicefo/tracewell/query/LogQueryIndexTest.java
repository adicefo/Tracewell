package io.github.adicefo.tracewell.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.adicefo.tracewell.TestcontainersConfiguration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** The SQL {@link LogQueryRepository} really generates must be able to use the V2 and V4 indexes. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class LogQueryIndexTest {

    private static final LogFilter NO_FILTER = new LogFilter(null, null, Set.of(), null, null, null, null);

    @Autowired
    JdbcTemplate jdbc;

    UUID projectId;

    @BeforeEach
    void insertEntries() {
        UUID owner = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash) VALUES ('owner@example.com', 'hash') RETURNING id", UUID.class);
        projectId = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'demo') RETURNING id", UUID.class, owner);
        // Enough rows, with ERROR rare, that the planner has real statistics to choose indexes from.
        // Errors have fingerprints, like after ingestion: ten groups.
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", level, message, properties, fingerprint)
                SELECT ?, now() - make_interval(secs => g),
                       CASE WHEN g % 100 = 0 THEN 'ERROR' ELSE 'INFO' END,
                       'request ' || g || ' handled',
                       jsonb_build_object('orderId', g::text),
                       CASE WHEN g % 100 = 0 THEN repeat(((g / 100) % 10)::text, 64) END
                FROM generate_series(1, 5000) AS g
                """, projectId);
        jdbc.execute("ANALYZE log_entries");
        jdbc.execute("SET LOCAL enable_seqscan = off");
    }

    @Test
    void defaultViewAndNextPageReadTheTimeIndexInOrder() {
        assertThat(plan(NO_FILTER, null)).contains("ix_log_entries_project_time").doesNotContain("Sort");
        assertThat(plan(NO_FILTER, new LogCursor(Instant.now(), Long.MAX_VALUE)))
                .contains("ix_log_entries_project_time").doesNotContain("Sort");
    }

    @Test
    void timeRangeUsesTheTimeIndex() {
        Instant now = Instant.now();
        assertThat(plan(new LogFilter(now.minusSeconds(600), now, Set.of(), null, null, null, null), null))
                .contains("ix_log_entries_project_time").doesNotContain("Sort");
    }

    @Test
    void rareLevelUsesTheLevelIndex() {
        assertThat(plan(new LogFilter(null, null, Set.of("ERROR"), null, null, null, null), null))
                .contains("ix_log_entries_project_level_time");
    }

    @Test
    void textSearchUsesTheFullTextIndex() {
        assertThat(plan(new LogFilter(null, null, Set.of(), null, "4242", null, null), null))
                .contains("ix_log_entries_message_fts");
    }

    @Test
    void propertyFilterUsesThePropertiesIndex() {
        assertThat(plan(new LogFilter(null, null, Set.of(), null, null, "{\"orderId\":\"4242\"}", null), null))
                .contains("ix_log_entries_properties");
    }

    @Test
    void errorGroupDrillDownReadsTheFingerprintIndexInOrder() {
        LogFilter group = LogFilter.fingerprint("3".repeat(64));
        assertThat(plan(group, null)).contains("ix_log_entries_project_fingerprint_time").doesNotContain("Sort");
        assertThat(plan(group, new LogCursor(Instant.now(), Long.MAX_VALUE)))
                .contains("ix_log_entries_project_fingerprint_time").doesNotContain("Sort");
    }

    private String plan(LogFilter filter, LogCursor cursor) {
        LogQueryRepository.Statement statement = LogQueryRepository.buildStatement(projectId, filter, cursor, 51);
        return String.join("\n", jdbc.queryForList("EXPLAIN " + statement.sql(), String.class, statement.args()));
    }
}
