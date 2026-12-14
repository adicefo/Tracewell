package io.github.adicefo.tracewell.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.adicefo.tracewell.auth.User;
import io.github.adicefo.tracewell.auth.UserRepository;
import io.github.adicefo.tracewell.project.Project;
import io.github.adicefo.tracewell.project.ProjectRepository;
import io.github.adicefo.tracewell.TestcontainersConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class ApiKeyRepositoryTest {

    static final String HASH_A = "a".repeat(64);
    static final String HASH_B = "b".repeat(64);

    @Autowired
    ApiKeyRepository keys;

    @Autowired
    ProjectRepository projects;

    @Autowired
    UserRepository users;

    @Autowired
    EntityManager em;

    UUID projectA;
    UUID projectB;

    @BeforeEach
    void createProjects() {
        UUID owner = users.save(new User("owner@example.com", "hash")).getId();
        projectA = projects.save(new Project(owner, "a")).getId();
        projectB = projects.save(new Project(owner, "b")).getId();
    }

    @Test
    void findsKeyByPrefix() {
        ApiKey key = keys.saveAndFlush(new ApiKey(projectA, "ci", "tw_abc12345", HASH_A));

        assertThat(keys.findByKeyPrefix("tw_abc12345")).contains(key);
        assertThat(keys.findByKeyPrefix("tw_unknown")).isEmpty();
    }

    @Test
    void rejectsDuplicatePrefix() {
        keys.saveAndFlush(new ApiKey(projectA, "one", "tw_same", HASH_A));

        assertThatThrownBy(() -> keys.saveAndFlush(new ApiKey(projectB, "two", "tw_same", HASH_B)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsHashThatIsNotHexSha256() {
        assertThatThrownBy(() -> keys.saveAndFlush(new ApiKey(projectA, "bad", "tw_bad", "not-a-hash")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void projectScopedLookupDoesNotFindKeyOfAnotherProject() {
        ApiKey key = keys.saveAndFlush(new ApiKey(projectA, "ci", "tw_a", HASH_A));
        keys.saveAndFlush(new ApiKey(projectB, "ci", "tw_b", HASH_B));

        assertThat(keys.findByIdAndProjectId(key.getId(), projectA)).contains(key);
        assertThat(keys.findByIdAndProjectId(key.getId(), projectB)).isEmpty();
        assertThat(keys.findAllByProjectIdOrderByCreatedAtAsc(projectA)).containsExactly(key);
    }

    @Test
    void revokePersistsAndKeepsFirstRevocationTime() {
        ApiKey key = keys.saveAndFlush(new ApiKey(projectA, "ci", "tw_a", HASH_A));
        Instant first = Instant.now().truncatedTo(ChronoUnit.MICROS);

        key.revoke(first);
        key.revoke(first.plusSeconds(60));
        keys.flush();
        em.clear();

        ApiKey reloaded = keys.findById(key.getId()).orElseThrow();
        assertThat(reloaded.isRevoked()).isTrue();
        assertThat(reloaded.getRevokedAt()).isEqualTo(first);
    }

    @Test
    void touchLastUsedNeverMovesBackwards() {
        ApiKey key = keys.saveAndFlush(new ApiKey(projectA, "ci", "tw_a", HASH_A));
        Instant later = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant earlier = later.minusSeconds(30);

        assertThat(keys.touchLastUsed(key.getId(), later)).isEqualTo(1);
        assertThat(keys.touchLastUsed(key.getId(), earlier)).isZero();
        em.clear();

        assertThat(keys.findById(key.getId()).orElseThrow().getLastUsedAt()).isEqualTo(later);
    }

    @Test
    void deletingProjectDeletesItsKeys() {
        ApiKey key = keys.saveAndFlush(new ApiKey(projectA, "ci", "tw_a", HASH_A));
        em.clear();

        em.createNativeQuery("DELETE FROM projects WHERE id = :id").setParameter("id", projectA).executeUpdate();

        assertThat(keys.findById(key.getId())).isEmpty();
    }
}
