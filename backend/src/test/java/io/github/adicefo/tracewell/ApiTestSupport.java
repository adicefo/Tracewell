package io.github.adicefo.tracewell;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Base for API tests: full application, full security filter chain, real Postgres.
 * Tests don't share state through fixed data: every test registers its own users with unique emails,
 * so they can run in any order against one database without cleanup.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class ApiTestSupport {

    protected static final String PASSWORD = "correct horse battery";

    @Autowired
    protected MockMvc mvc;

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    protected static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    protected static MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    protected void register(String email, String password) throws Exception {
        mvc.perform(json(post("/api/auth/register"), """
                {"email": "%s", "password": "%s"}
                """.formatted(email, password)))
                .andExpect(status().isCreated());
    }

    protected String login(String email, String password) throws Exception {
        String body = mvc.perform(json(post("/api/auth/login"), """
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    /** Registers a fresh user and returns a valid access token for them. */
    protected String newUserToken() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD);
        return login(email, PASSWORD);
    }

    protected String createProject(String token, String name) throws Exception {
        String body = mvc.perform(withToken(json(post("/api/projects"), """
                        {"name": "%s"}
                        """.formatted(name)), token))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    /** Returns the response JSON of the created key (it holds the only copy of the full key). */
    protected String createKey(String token, String projectId, String name) throws Exception {
        return mvc.perform(withToken(json(post("/api/projects/{id}/keys", projectId), """
                        {"name": "%s"}
                        """.formatted(name)), token))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }

    /** Creates a key and returns the full key, ready for an {@code X-API-Key} header. */
    protected String createApiKey(String token, String projectId) throws Exception {
        return JsonPath.read(createKey(token, projectId, "test"), "$.key");
    }
}
