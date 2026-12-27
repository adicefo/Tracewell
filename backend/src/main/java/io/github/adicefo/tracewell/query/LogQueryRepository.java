package io.github.adicefo.tracewell.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The explorer query. Only conditions for filters that are set end up in the SQL, so the planner can pick
 * the index that fits them. Values are always bound as parameters, never concatenated.
 */
@Repository
class LogQueryRepository {

    private final JdbcTemplate jdbc;

    LogQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Newest first; {@code cursor} may be null (first page). The caller must have checked project ownership. */
    List<LogEntry> find(UUID projectId, LogFilter filter, LogCursor cursor, int maxRows) {
        Statement statement = buildStatement(projectId, filter, cursor, maxRows);
        return jdbc.query(statement.sql(), (rs, rowNum) -> mapRow(rs), statement.args());
    }

    record Statement(String sql, Object[] args) {
    }

    /** Separate from {@link #find} so tests can EXPLAIN exactly the SQL that runs in production. */
    static Statement buildStatement(UUID projectId, LogFilter filter, LogCursor cursor, int maxRows) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, "timestamp", received_at, level, service, logger, message,
                       exception_class, stack_trace, properties::text AS properties
                FROM log_entries
                WHERE project_id = ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(projectId);

        if (filter.from() != null) {
            sql.append("AND \"timestamp\" >= ?\n");
            args.add(utc(filter.from()));
        }
        if (filter.to() != null) {
            sql.append("AND \"timestamp\" < ?\n");
            args.add(utc(filter.to()));
        }
        if (!filter.levels().isEmpty()) {
            sql.append("AND level IN (")
                    .append(String.join(", ", Collections.nCopies(filter.levels().size(), "?")))
                    .append(")\n");
            args.addAll(filter.levels());
        }
        if (filter.service() != null) {
            sql.append("AND service = ?\n");
            args.add(filter.service());
        }
        if (filter.text() != null) {
            // websearch_to_tsquery accepts any user input (quotes, -word) without syntax errors. The
            // left side must match the expression of ix_log_entries_message_fts.
            sql.append("AND to_tsvector('simple', message) @@ websearch_to_tsquery('simple', ?)\n");
            args.add(filter.text());
        }
        if (filter.propertiesJson() != null) {
            sql.append("AND properties @> ?::jsonb\n");
            args.add(filter.propertiesJson());
        }
        if (filter.fingerprint() != null) {
            // Implies fingerprint IS NOT NULL, so the partial ix_log_entries_project_fingerprint_time applies.
            sql.append("AND fingerprint = ?\n");
            args.add(filter.fingerprint());
        }
        if (cursor != null) {
            // Row comparison: strictly older, with the id breaking ties between equal timestamps.
            sql.append("AND (\"timestamp\", id) < (?, ?)\n");
            args.add(utc(cursor.timestamp()));
            args.add(cursor.id());
        }
        sql.append("ORDER BY \"timestamp\" DESC, id DESC\nLIMIT ?");
        args.add(maxRows);
        return new Statement(sql.toString(), args.toArray());
    }

    private static LogEntry mapRow(ResultSet rs) throws SQLException {
        return new LogEntry(
                rs.getLong("id"),
                rs.getObject("timestamp", OffsetDateTime.class).toInstant(),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                rs.getString("level"),
                rs.getString("service"),
                rs.getString("logger"),
                rs.getString("message"),
                rs.getString("exception_class"),
                rs.getString("stack_trace"),
                rs.getString("properties"));
    }

    // The PostgreSQL driver maps OffsetDateTime (not Instant) to timestamptz.
    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
