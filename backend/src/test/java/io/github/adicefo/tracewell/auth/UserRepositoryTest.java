package io.github.adicefo.tracewell.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.adicefo.tracewell.TestcontainersConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class UserRepositoryTest {

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void savesUserWithGeneratedIdAndNormalizedEmail() {
        User saved = users.saveAndFlush(new User("  Alice@Example.COM ", "hash"));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(users.findByEmail("alice@example.com")).contains(saved);
        assertThat(users.existsByEmail("alice@example.com")).isTrue();
        assertThat(users.existsByEmail("bob@example.com")).isFalse();
    }

    @Test
    void rejectsDuplicateEmailRegardlessOfCase() {
        users.saveAndFlush(new User("alice@example.com", "hash"));

        assertThatThrownBy(() -> users.saveAndFlush(new User("ALICE@example.com", "other")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsEmailThatWasNotLowercased() {
        // Guards against code paths that bypass User's normalization, e.g. raw SQL.
        assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO users (email, password_hash) VALUES ('Mixed@Example.com', 'hash')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
