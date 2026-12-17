package io.github.adicefo.tracewell.project;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.mock.web.MockHttpServletResponse;

class ProjectApiTest extends ApiTestSupport {

    @Autowired
    ProjectRepository projects;

    @Test
    void createListGetAndDeleteOwnProject() throws Exception {
        String token = newUserToken();

        String body = mvc.perform(withToken(json(post("/api/projects"), """
                        {"name": "  checkout-service  "}
                        """), token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("checkout-service"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        createProject(token, "second");

        mvc.perform(withToken(get("/api/projects"), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[1].name").value("second"));

        mvc.perform(withToken(get("/api/projects/{id}", id), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("checkout-service"));

        mvc.perform(withToken(delete("/api/projects/{id}", id), token))
                .andExpect(status().isNoContent());
        mvc.perform(withToken(get("/api/projects/{id}", id), token))
                .andExpect(status().isNotFound());
    }

    @Test
    void createReturnsLocationOfNewProject() throws Exception {
        String token = newUserToken();

        MockHttpServletResponse response = mvc.perform(withToken(json(post("/api/projects"), """
                        {"name": "with-location"}
                        """), token))
                .andExpect(status().isCreated())
                .andReturn().getResponse();

        String id = JsonPath.read(response.getContentAsString(), "$.id");
        assertThat(response.getHeader("Location")).endsWith("/api/projects/" + id);
    }

    @Test
    void createRejectsBlankOrTooLongName() throws Exception {
        String token = newUserToken();

        for (String name : new String[] {"   ", "x".repeat(101)}) {
            mvc.perform(withToken(json(post("/api/projects"), """
                            {"name": "%s"}
                            """.formatted(name)), token))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.errors.name").isNotEmpty());
        }
    }

    @Test
    void unknownProjectIs404Problem() throws Exception {
        String token = newUserToken();

        mvc.perform(withToken(get("/api/projects/{id}", UUID.randomUUID()), token))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Project not found"));
    }

    @Test
    void malformedProjectIdIs400() throws Exception {
        String token = newUserToken();

        mvc.perform(withToken(get("/api/projects/{id}", "not-a-uuid"), token))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void userCannotSeeOrDeleteAnotherUsersProject() throws Exception {
        String alice = newUserToken();
        String bob = newUserToken();
        String aliceProject = createProject(alice, "alice-only");

        mvc.perform(withToken(get("/api/projects"), bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        // 404 rather than 403, so Bob can't even confirm the project exists.
        mvc.perform(withToken(get("/api/projects/{id}", aliceProject), bob))
                .andExpect(status().isNotFound());
        mvc.perform(withToken(delete("/api/projects/{id}", aliceProject), bob))
                .andExpect(status().isNotFound());

        assertThat(projects.existsById(UUID.fromString(aliceProject))).isTrue();
        mvc.perform(withToken(get("/api/projects/{id}", aliceProject), alice))
                .andExpect(status().isOk());
    }
}
