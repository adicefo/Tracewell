package io.github.adicefo.tracewell.errorgroup;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@code error_groups} with plain SQL: the upsert needs {@code ON CONFLICT}, which JPA has no word for. */
@Repository
public class ErrorGroupRepository {

    // A new fingerprint creates the group; a known one widens its time span and adds to the count.
    // The title is kept from the first occurrence.
    private static final String UPSERT_SQL = """
            INSERT INTO error_groups (project_id, fingerprint, title, first_seen, last_seen, occurrence_count)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (project_id, fingerprint) DO UPDATE SET
                first_seen = LEAST(error_groups.first_seen, EXCLUDED.first_seen),
                last_seen = GREATEST(error_groups.last_seen, EXCLUDED.last_seen),
                occurrence_count = error_groups.occurrence_count + EXCLUDED.occurrence_count
            """;

    private static final String COLUMNS = "id, fingerprint, title, first_seen, last_seen, occurrence_count";

    // Package-private so the index test can EXPLAIN exactly these statements.
    static final String FIRST_PAGE_SQL = "SELECT " + COLUMNS + """
             FROM error_groups
            WHERE project_id = ?
            ORDER BY last_seen DESC, id DESC
            LIMIT ?
            """;
    // Row comparison: strictly older, with the id breaking ties between equal last_seen times.
    static final String NEXT_PAGE_SQL = "SELECT " + COLUMNS + """
             FROM error_groups
            WHERE project_id = ? AND (last_seen, id) < (?, ?)
            ORDER BY last_seen DESC, id DESC
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;

    public ErrorGroupRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One entry that was written with a fingerprint. */
    public record Occurrence(UUID projectId, ErrorFingerprint fingerprint, Instant timestamp) {
    }

    /**
     * Counts written entries into their groups. Must run in the transaction that inserted the entries, so
     * groups and entries commit (or roll back) together. One row per group, however many entries it got.
     */
    public void record(List<Occurrence> occurrences) {
        if (occurrences.isEmpty()) {
            return;
        }
        List<GroupDelta> deltas = aggregate(occurrences);
        jdbc.batchUpdate(UPSERT_SQL, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                GroupDelta delta = deltas.get(i);
                ps.setObject(1, delta.projectId);
                ps.setString(2, delta.hash);
                ps.setString(3, delta.title);
                ps.setObject(4, utc(delta.firstSeen));
                ps.setObject(5, utc(delta.lastSeen));
                ps.setLong(6, delta.count);
            }

            @Override
            public int getBatchSize() {
                return deltas.size();
            }
        });
    }

    /** Most recently seen first; {@code cursor} may be null (first page). The caller must have checked ownership. */
    List<ErrorGroup> findPage(UUID projectId, ErrorGroupCursor cursor, int maxRows) {
        if (cursor == null) {
            return jdbc.query(FIRST_PAGE_SQL, (rs, rowNum) -> mapRow(rs), projectId, maxRows);
        }
        return jdbc.query(NEXT_PAGE_SQL, (rs, rowNum) -> mapRow(rs),
                projectId, utc(cursor.lastSeen()), cursor.id(), maxRows);
    }

    /** Scoped by project, so a group id from another project is simply not found. */
    Optional<StoredGroup> find(UUID projectId, UUID groupId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM error_groups WHERE project_id = ? AND id = ?",
                (rs, rowNum) -> new StoredGroup(mapRow(rs), rs.getString("fingerprint")), projectId, groupId)
                .stream().findFirst();
    }

    /** A group as returned by the API, plus the fingerprint that links it to its entries. */
    record StoredGroup(ErrorGroup group, String fingerprint) {
    }

    private static final class GroupDelta {
        final UUID projectId;
        final String hash;
        final String title;
        Instant firstSeen;
        Instant lastSeen;
        long count;

        GroupDelta(Occurrence occurrence) {
            this.projectId = occurrence.projectId();
            this.hash = occurrence.fingerprint().hash();
            this.title = occurrence.fingerprint().title();
            this.firstSeen = occurrence.timestamp();
            this.lastSeen = occurrence.timestamp();
        }
    }

    private static List<GroupDelta> aggregate(List<Occurrence> occurrences) {
        Map<String, GroupDelta> byGroup = new LinkedHashMap<>();
        for (Occurrence occurrence : occurrences) {
            GroupDelta delta = byGroup.computeIfAbsent(
                    occurrence.projectId() + "/" + occurrence.fingerprint().hash(), key -> new GroupDelta(occurrence));
            if (occurrence.timestamp().isBefore(delta.firstSeen)) {
                delta.firstSeen = occurrence.timestamp();
            }
            if (occurrence.timestamp().isAfter(delta.lastSeen)) {
                delta.lastSeen = occurrence.timestamp();
            }
            delta.count++;
        }
        // A fixed order means concurrent upserts (should there ever be more than one writer) lock rows in the
        // same order and can't deadlock.
        List<GroupDelta> deltas = new ArrayList<>(byGroup.values());
        deltas.sort(Comparator.comparing((GroupDelta d) -> d.projectId).thenComparing(d -> d.hash));
        return deltas;
    }

    private static ErrorGroup mapRow(ResultSet rs) throws SQLException {
        return new ErrorGroup(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                rs.getObject("first_seen", OffsetDateTime.class).toInstant(),
                rs.getObject("last_seen", OffsetDateTime.class).toInstant(),
                rs.getLong("occurrence_count"));
    }

    // The PostgreSQL driver maps OffsetDateTime (not Instant) to timestamptz.
    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
