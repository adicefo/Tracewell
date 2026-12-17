package io.github.adicefo.tracewell.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.github.adicefo.tracewell.ApiTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class ApiKeyApiTest extends ApiTestSupport {

    @Autowired
    ApiKeyRepository keys;

    @Test
    void createReturnsFullKeyOnceAndStoresOnlyItsHash() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");

        String created = createKey(token, projectId, "  production  ");
        String plainKey = JsonPath.read(created, "$.key");
        String keyId = JsonPath.read(created, "$.id");
        assertThat(plainKey).startsWith("tw_").hasSize(46);
        assertThat((String) JsonPath.read(created, "$.prefix")).isEqualTo(plainKey.substring(0, 12));
        assertThat((String) JsonPath.read(created, "$.name")).isEqualTo("production");

        ApiKey stored = keys.findById(UUID.fromString(keyId)).orElseThrow();
        assertThat(stored.getKeyHash()).isEqualTo(ApiKeys.hash(plainKey)).isNotEqualTo(plainKey);
        assertThat(stored.getKeyPrefix()).isEqualTo(plainKey.substring(0, 12));

        // After creation, the key is never returned again: only the prefix.
        String list = mvc.perform(withToken(get("/api/projects/{id}/keys", projectId), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(keyId))
                .andExpect(jsonPath("$[0].prefix").value(plainKey.substring(0, 12)))
                .andExpect(jsonPath("$[0].key").doesNotExist())
                .andExpect(jsonPath("$[0].keyHash").doesNotExist())
                .andExpect(jsonPath("$[0].revokedAt").value(nullValue()))
                .andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain(plainKey).doesNotContain(stored.getKeyHash());
    }

    @Test
    void eachKeyIsDifferent() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");

        String first = JsonPath.read(createKey(token, projectId, "one"), "$.key");
        String second = JsonPath.read(createKey(token, projectId, "two"), "$.key");

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void createRejectsBlankName() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");

        mvc.perform(withToken(json(post("/api/projects/{id}/keys", projectId), """
                        {"name": ""}
                        """), token))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.name").isNotEmpty());
    }

    @Test
    void revokeMarksKeyRevokedAndIsIdempotent() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");
        String keyId = JsonPath.read(createKey(token, projectId, "ci"), "$.id");

        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectId, keyId), token))
                .andExpect(status().isNoContent());
        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectId, keyId), token))
                .andExpect(status().isNoContent());

        mvc.perform(withToken(get("/api/projects/{id}/keys", projectId), token))
                .andExpect(jsonPath("$[0].revokedAt").isNotEmpty());
        assertThat(keys.findById(UUID.fromString(keyId)).orElseThrow().isRevoked()).isTrue();
    }

    @Test
    void revokeUnknownKeyIs404() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "app");

        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectId, UUID.randomUUID()), token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("API key not found"));
    }

    @Test
    void keyCannotBeRevokedThroughAnotherProjectOfTheSameUser() throws Exception {
        String token = newUserToken();
        String projectA = createProject(token, "a");
        String projectB = createProject(token, "b");
        String keyOfA = JsonPath.read(createKey(token, projectA, "ci"), "$.id");

        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", projectB, keyOfA), token))
                .andExpect(status().isNotFound());

        assertThat(keys.findById(UUID.fromString(keyOfA)).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    void userCannotListCreateOrRevokeKeysOfAnotherUsersProject() throws Exception {
        String alice = newUserToken();
        String bob = newUserToken();
        String aliceProject = createProject(alice, "alice-app");
        String aliceKey = JsonPath.read(createKey(alice, aliceProject, "prod"), "$.id");
        String bobProject = createProject(bob, "bob-app");

        mvc.perform(withToken(get("/api/projects/{id}/keys", aliceProject), bob))
                .andExpect(status().isNotFound());
        mvc.perform(withToken(json(post("/api/projects/{id}/keys", aliceProject), """
                        {"name": "sneaky"}
                        """), bob))
                .andExpect(status().isNotFound());
        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", aliceProject, aliceKey), bob))
                .andExpect(status().isNotFound());
        // Pairing Alice's key with Bob's own project must not work either.
        mvc.perform(withToken(delete("/api/projects/{id}/keys/{keyId}", bobProject, aliceKey), bob))
                .andExpect(status().isNotFound());

        assertThat(keys.findAllByProjectIdOrderByCreatedAtAsc(UUID.fromString(aliceProject)))
                .singleElement()
                .satisfies(key -> assertThat(key.isRevoked()).isFalse());
    }

    @Test
    void deletingProjectDeletesItsKeys() throws Exception {
        String token = newUserToken();
        String projectId = createProject(token, "short-lived");
        String keyId = JsonPath.read(createKey(token, projectId, "ci"), "$.id");

        mvc.perform(withToken(delete("/api/projects/{id}", projectId), token))
                .andExpect(status().isNoContent());

        assertThat(keys.findById(UUID.fromString(keyId))).isEmpty();
    }

    @Test
    void keysEndpointsRequireLogin() throws Exception {
        mvc.perform(get("/api/projects/{id}/keys", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    /** Returns the response JSON of the created key (it holds the only copy of the full key). */
    private String createKey(String token, String projectId, String name) throws Exception {
        return mvc.perform(withToken(json(post("/api/projects/{id}/keys", projectId), """
                        {"name": "%s"}
                        """.formatted(name)), token))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }
}
