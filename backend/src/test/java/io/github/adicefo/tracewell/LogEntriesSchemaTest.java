package io.github.adicefo.tracewell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * log_entries has no JPA entity (it is written in batches and queried with plain SQL),
 * so these tests check the schema directly: constraints, defaults, cascades, and that the
 * query shapes we plan to use can actually use the indexes from V2.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class LogEntriesSchemaTest {

    @Autowired
    JdbcTemplate jdbc;

    UUID projectId;

    @BeforeEach
    void createProject() {
        UUID owner = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash) VALUES ('owner@example.com', 'hash') RETURNING id", UUID.class);
        projectId = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'demo') RETURNING id", UUID.class, owner);
    }

    @Test
    void insertsEntryAndFillsDefaults() {
        Long id = jdbc.queryForObject("""
                INSERT INTO log_entries (project_id, "timestamp", level, message)
                VALUES (?, now(), 'INFO', 'hello') RETURNING id
                """, Long.class, projectId);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT received_at, properties::text AS props, fingerprint FROM log_entries WHERE id = ?", id);
        assertThat(row.get("received_at")).isNotNull();
        assertThat(row.get("props")).isEqualTo("{}");
        assertThat(row.get("fingerprint")).isNull();
    }

    @Test
    void acceptsEveryKnownLevel() {
        for (String level : List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL")) {
            insert(level, "msg", "{}");
        }
        assertThat(count()).isEqualTo(6);
    }

    @Test
    void rejectsUnknownLevel() {
        assertThatThrownBy(() -> insert("WARNING", "msg", "{}")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsPropertiesThatAreNotAnObject() {
        assertThatThrownBy(() -> insert("INFO", "msg", "[1,2]")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsEntryForUnknownProject() {
        projectId = UUID.randomUUID();
        assertThatThrownBy(() -> insert("INFO", "msg", "{}")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingProjectDeletesItsEntries() {
        insert("INFO", "msg", "{}");

        jdbc.update("DELETE FROM projects WHERE id = ?", projectId);

        assertThat(count()).isZero();
    }

    @Test
    void explorerQueriesUseTheIndexes() {
        // Enough rows, with ERROR rare, that the planner has real statistics to choose indexes from.
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", level, message, properties)
                SELECT ?, now() - make_interval(secs => g),
                       CASE WHEN g % 100 = 0 THEN 'ERROR' ELSE 'INFO' END,
                       'request ' || g || ' handled',
                       jsonb_build_object('orderId', g::text)
                FROM generate_series(1, 5000) AS g
                """, projectId);
        jdbc.execute("ANALYZE log_entries");
        jdbc.execute("SET LOCAL enable_seqscan = off");
        String project = "'" + projectId + "'";

        assertThat(plan("""
                SELECT id FROM log_entries
                WHERE project_id = %s AND ("timestamp", id) < (now(), 9223372036854775807)
                ORDER BY "timestamp" DESC, id DESC LIMIT 50
                """.formatted(project)))
                .contains("ix_log_entries_project_time");

        assertThat(plan("""
                SELECT id FROM log_entries
                WHERE project_id = %s AND level = 'ERROR'
                ORDER BY "timestamp" DESC LIMIT 50
                """.formatted(project)))
                .contains("ix_log_entries_project_level_time");

        assertThat(plan("""
                SELECT id FROM log_entries
                WHERE project_id = %s AND to_tsvector('simple', message) @@ plainto_tsquery('simple', 'request 42')
                """.formatted(project)))
                .contains("ix_log_entries_message_fts");

        assertThat(plan("""
                SELECT id FROM log_entries
                WHERE project_id = %s AND properties @> '{"orderId":"42"}'
                """.formatted(project)))
                .contains("ix_log_entries_properties");
    }

    private void insert(String level, String message, String propertiesJson) {
        jdbc.update("""
                INSERT INTO log_entries (project_id, "timestamp", level, message, properties)
                VALUES (?, now(), ?, ?, ?::jsonb)
                """, projectId, level, message, propertiesJson);
    }

    private long count() {
        return jdbc.queryForObject("SELECT count(*) FROM log_entries WHERE project_id = ?", Long.class, projectId);
    }

    private String plan(String sql) {
        return jdbc.queryForList("EXPLAIN " + sql, String.class).stream().collect(Collectors.joining("\n"));
    }
}
