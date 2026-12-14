package io.github.adicefo.tracewell.project;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.adicefo.tracewell.auth.User;
import io.github.adicefo.tracewell.auth.UserRepository;
import io.github.adicefo.tracewell.TestcontainersConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class ProjectRepositoryTest {

    @Autowired
    ProjectRepository projects;

    @Autowired
    UserRepository users;

    @Autowired
    EntityManager em;

    UUID alice;
    UUID bob;

    @BeforeEach
    void createUsers() {
        alice = users.save(new User("alice@example.com", "hash")).getId();
        bob = users.save(new User("bob@example.com", "hash")).getId();
    }

    @Test
    void listsOnlyTheOwnersProjectsInCreationOrder() {
        Project first = projects.saveAndFlush(new Project(alice, "first"));
        Project second = projects.saveAndFlush(new Project(alice, "second"));
        projects.saveAndFlush(new Project(bob, "bobs"));

        assertThat(projects.findAllByOwnerIdOrderByCreatedAtAsc(alice)).containsExactly(first, second);
    }

    @Test
    void ownerScopedLookupDoesNotFindAnotherUsersProject() {
        Project bobs = projects.saveAndFlush(new Project(bob, "bobs"));

        assertThat(projects.findByIdAndOwnerId(bobs.getId(), bob)).contains(bobs);
        assertThat(projects.findByIdAndOwnerId(bobs.getId(), alice)).isEmpty();
        assertThat(projects.existsByIdAndOwnerId(bobs.getId(), alice)).isFalse();
    }

    @Test
    void deletingUserDeletesTheirProjects() {
        Project alices = projects.saveAndFlush(new Project(alice, "alices"));
        em.clear();

        em.createNativeQuery("DELETE FROM users WHERE id = :id").setParameter("id", alice).executeUpdate();

        assertThat(projects.findById(alices.getId())).isEmpty();
    }
}
