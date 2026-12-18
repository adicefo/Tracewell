package io.github.adicefo.tracewell.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.adicefo.tracewell.ApiTestSupport;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

class AuthApiTest extends ApiTestSupport {

    @Autowired
    UserRepository users;

    @Autowired
    JwtEncoder jwtEncoder;

    @Test
    void registerCreatesUserWithLowercasedEmailAndHashedPassword() throws Exception {
        String email = uniqueEmail();

        mvc.perform(json(post("/api/auth/register"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(email.toUpperCase(), PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        User user = users.findByEmail(email).orElseThrow();
        assertThat(user.getPasswordHash()).startsWith("{bcrypt}").doesNotContain(PASSWORD);
    }

    @Test
    void registerRejectsEmailThatDiffersOnlyInCase() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD);

        mvc.perform(json(post("/api/auth/register"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(email.toUpperCase(), PASSWORD)))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Email is already registered"));
    }

    @Test
    void registerRejectsInvalidInputWithFieldErrors() throws Exception {
        mvc.perform(json(post("/api/auth/register"), """
                        {"email": "not-an-email", "password": "short"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.email").isNotEmpty())
                .andExpect(jsonPath("$.errors.password").isNotEmpty());
    }

    @Test
    void registerRejectsPasswordLongerThan72Bytes() throws Exception {
        // 40 characters pass @Size, but they are 80 bytes in UTF-8, past BCrypt's limit.
        String password = "é".repeat(40);

        mvc.perform(json(post("/api/auth/register"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(uniqueEmail(), password)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.passwordWithinByteLimit").isNotEmpty());
    }

    @Test
    void registerRejectsMalformedJson() throws Exception {
        mvc.perform(json(post("/api/auth/register"), "{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void loginReturnsBearerTokenThatAuthenticatesApiCalls() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD);

        mvc.perform(json(post("/api/auth/login"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());

        String token = login(email.toUpperCase(), PASSWORD);
        mvc.perform(withToken(get("/api/projects"), token))
                .andExpect(status().isOk());
    }

    @Test
    void loginWithWrongPasswordOrUnknownEmailGivesTheSame401() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD);

        for (String[] credentials : new String[][] {{email, "wrong password"}, {uniqueEmail(), PASSWORD}}) {
            mvc.perform(json(post("/api/auth/login"), """
                            {"email": "%s", "password": "%s"}
                            """.formatted(credentials[0], credentials[1])))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        }
    }

    @Test
    void loginWithOverlongPasswordIs401NotServerError() throws Exception {
        mvc.perform(json(post("/api/auth/login"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(uniqueEmail(), "x".repeat(200))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void protectedEndpointWithoutTokenReturns401Problem() throws Exception {
        mvc.perform(get("/api/projects"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.detail").value("Missing or invalid access token"));
    }

    @Test
    void rejectsGarbageToken() throws Exception {
        mvc.perform(withToken(get("/api/projects"), "not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer error=\"invalid_token\""))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        Instant past = Instant.now().minusSeconds(7200);
        String token = sign(jwtEncoder, claims(JwtConfig.ISSUER, past, past.plusSeconds(3600)));

        mvc.perform(withToken(get("/api/projects"), token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsTokenFromAnotherIssuer() throws Exception {
        Instant now = Instant.now();
        String token = sign(jwtEncoder, claims("someone-else", now, now.plusSeconds(3600)));

        mvc.perform(withToken(get("/api/projects"), token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() throws Exception {
        JwtEncoder foreignEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(JwtConfig.signingKey(null)));
        Instant now = Instant.now();
        String token = sign(foreignEncoder, claims(JwtConfig.ISSUER, now, now.plusSeconds(3600)));

        mvc.perform(withToken(get("/api/projects"), token))
                .andExpect(status().isUnauthorized());
    }

    private static JwtClaimsSet claims(String issuer, Instant issuedAt, Instant expiresAt) {
        return JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(UUID.randomUUID().toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
    }

    private static String sign(JwtEncoder encoder, JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
