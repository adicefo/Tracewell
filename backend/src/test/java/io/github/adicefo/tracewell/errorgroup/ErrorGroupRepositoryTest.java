package io.github.adicefo.tracewell.errorgroup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.adicefo.tracewell.TestcontainersConfiguration;
import io.github.adicefo.tracewell.errorgroup.ErrorGroupRepository.Occurrence;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class ErrorGroupRepositoryTest {

    private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");
    private static final ErrorFingerprint NPE = new ErrorFingerprint("a".repeat(64), "NullPointerException in A.b");
    private static final ErrorFingerprint TIMEOUT = new ErrorFingerprint("b".repeat(64), "Timeout in C.d");

    @Autowired
    JdbcTemplate jdbc;

    ErrorGroupRepository repository;
    UUID projectA;
    UUID projectB;

    @BeforeEach
    void setUp() {
        repository = new ErrorGroupRepository(jdbc);
        UUID owner = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash) VALUES ('owner@example.com', 'hash') RETURNING id", UUID.class);
        projectA = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'a') RETURNING id", UUID.class, owner);
        projectB = jdbc.queryForObject(
                "INSERT INTO projects (owner_id, name) VALUES (?, 'b') RETURNING id", UUID.class, owner);
    }

    @Test
    void recordCreatesOneGroupPerFingerprintAndProject() {
        repository.record(List.of(
                new Occurrence(projectA, NPE, NOON),
                new Occurrence(projectA, NPE, NOON.minusSeconds(60)),
                new Occurrence(projectA, NPE, NOON.plusSeconds(60)),
                new Occurrence(projectA, TIMEOUT, NOON),
                new Occurrence(projectB, NPE, NOON)));

        List<ErrorGroup> groupsA = repository.findPage(projectA, null, 10);
        assertThat(groupsA).extracting(ErrorGroup::title, ErrorGroup::occurrenceCount)
                .containsExactly(
                        tuple("NullPointerException in A.b", 3L),
                        tuple("Timeout in C.d", 1L));
        assertThat(groupsA.getFirst().firstSeen()).isEqualTo(NOON.minusSeconds(60));
        assertThat(groupsA.getFirst().lastSeen()).isEqualTo(NOON.plusSeconds(60));
        assertThat(repository.findPage(projectB, null, 10)).extracting(ErrorGroup::occurrenceCount).containsExactly(1L);
    }

    @Test
    void recordAddsToAnExistingGroupAndWidensItsTimeSpan() {
        repository.record(List.of(new Occurrence(projectA, NPE, NOON)));
        repository.record(List.of(
                new Occurrence(projectA, new ErrorFingerprint(NPE.hash(), "a different title"), NOON.plusSeconds(10)),
                new Occurrence(projectA, NPE, NOON.minusSeconds(10))));

        ErrorGroup group = repository.findPage(projectA, null, 10).getFirst();
        assertThat(group.occurrenceCount()).isEqualTo(3);
        assertThat(group.firstSeen()).isEqualTo(NOON.minusSeconds(10));
        assertThat(group.lastSeen()).isEqualTo(NOON.plusSeconds(10));
        // The first occurrence named the group.
        assertThat(group.title()).isEqualTo(NPE.title());
    }

    @Test
    void recordOfNothingDoesNothing() {
        repository.record(List.of());

        assertThat(repository.findPage(projectA, null, 10)).isEmpty();
    }

    @Test
    void pagesAreSortedByLastSeenWithoutDuplicatesOrGaps() {
        for (int i = 0; i < 7; i++) {
            // Pairs of equal last_seen, so page borders fall between groups with the same time.
            repository.record(List.of(new Occurrence(projectA, fingerprint(i), NOON.minusSeconds(i / 2))));
        }

        List<ErrorGroup> all = repository.findPage(projectA, null, 100);
        assertThat(all).hasSize(7);
        assertThat(all).extracting(ErrorGroup::lastSeen).isSortedAccordingTo((a, b) -> b.compareTo(a));

        List<ErrorGroup> paged = new ArrayList<>();
        ErrorGroupCursor cursor = null;
        List<ErrorGroup> page;
        do {
            page = repository.findPage(projectA, cursor, 3);
            paged.addAll(page);
            cursor = page.isEmpty() ? null : ErrorGroupCursor.after(page.getLast());
        } while (page.size() == 3);
        assertThat(paged).containsExactlyElementsOf(all);
    }

    @Test
    void findIsScopedToTheProject() {
        repository.record(List.of(new Occurrence(projectA, NPE, NOON)));
        UUID id = repository.findPage(projectA, null, 1).getFirst().id();

        assertThat(repository.find(projectA, id)).hasValueSatisfying(stored -> {
            assertThat(stored.fingerprint()).isEqualTo(NPE.hash());
            assertThat(stored.group().id()).isEqualTo(id);
        });
        assertThat(repository.find(projectB, id)).isEmpty();
        assertThat(repository.find(projectA, UUID.randomUUID())).isEmpty();
    }

    @Test
    void groupsAreDeletedWithTheirProject() {
        repository.record(List.of(new Occurrence(projectA, NPE, NOON)));

        jdbc.update("DELETE FROM projects WHERE id = ?", projectA);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM error_groups", Long.class)).isZero();
    }

    // One failing statement per test: it aborts the test's transaction.
    @Test
    void schemaRejectsInvalidFingerprints() {
        assertThatThrownBy(() -> insertGroup(projectA, "not-a-hash"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void schemaRejectsASecondGroupWithTheSameFingerprintInAProject() {
        insertGroup(projectA, NPE.hash());
        insertGroup(projectB, NPE.hash());

        assertThatThrownBy(() -> insertGroup(projectA, NPE.hash()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void groupListAndNextPagesReadTheirIndexInOrder() {
        jdbc.update("""
                INSERT INTO error_groups (project_id, fingerprint, title, first_seen, last_seen, occurrence_count)
                SELECT CASE WHEN g % 2 = 0 THEN ?::uuid ELSE ?::uuid END, lpad(to_hex(g), 64, '0'), 'group',
                       now() - make_interval(hours => g), now() - make_interval(mins => g), 1
                FROM generate_series(1, 4000) AS g
                """, projectA, projectB);
        jdbc.execute("ANALYZE error_groups");
        jdbc.execute("SET LOCAL enable_seqscan = off");

        assertThat(plan(ErrorGroupRepository.FIRST_PAGE_SQL, projectA, 51))
                .contains("ix_error_groups_project_last_seen").doesNotContain("Sort");
        assertThat(plan(ErrorGroupRepository.NEXT_PAGE_SQL, projectA,
                NOON.atOffset(ZoneOffset.UTC), UUID.randomUUID(), 51))
                .contains("ix_error_groups_project_last_seen").doesNotContain("Sort");
    }

    private String plan(String sql, Object... args) {
        return String.join("\n", jdbc.queryForList("EXPLAIN " + sql, String.class, args));
    }

    private void insertGroup(UUID projectId, String fingerprint) {
        jdbc.update("""
                INSERT INTO error_groups (project_id, fingerprint, title, first_seen, last_seen, occurrence_count)
                VALUES (?, ?, 'title', now(), now(), 1)
                """, projectId, fingerprint);
    }

    private static ErrorFingerprint fingerprint(int i) {
        return new ErrorFingerprint("%064x".formatted(i), "group " + i);
    }
}
