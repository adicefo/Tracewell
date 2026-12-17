package io.github.adicefo.tracewell.auth;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

    /** BCrypt ignores everything after 72 bytes, and Spring Security rejects longer input outright. */
    static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokens;

    // Checked when the email is unknown, so a failed login costs one BCrypt comparison either way
    // and response times don't reveal which emails have accounts.
    private final String dummyPasswordHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, TokenService tokens) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokens = tokens;
        this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public User register(String email, String password) {
        String normalizedEmail = User.normalizeEmail(email);
        if (users.existsByEmail(normalizedEmail)) {
            throw emailTaken();
        }
        try {
            return users.saveAndFlush(new User(normalizedEmail, passwordEncoder.encode(password)));
        } catch (DataIntegrityViolationException e) {
            // Two registrations for the same email raced past the check above; the unique index caught it.
            throw emailTaken();
        }
    }

    @Transactional(readOnly = true)
    public TokenService.AccessToken login(String email, String password) {
        Optional<User> user = users.findByEmail(User.normalizeEmail(email));
        // A password this long can never have been registered (see RegisterRequest), and the encoder would throw.
        boolean tooLong = password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES;
        boolean matches = !tooLong
                && passwordEncoder.matches(password, user.map(User::getPasswordHash).orElse(dummyPasswordHash));
        if (user.isEmpty() || !matches) {
            // One message for both cases, so the endpoint can't be used to probe for accounts.
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        return tokens.issue(user.get());
    }

    private static ResponseStatusException emailTaken() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered");
    }
}
