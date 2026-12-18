package io.github.adicefo.tracewell.project;

import io.github.adicefo.tracewell.auth.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/projects")
class ProjectController {

    private final ProjectService projectService;

    ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @GetMapping
    List<ProjectResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return projectService.list(CurrentUser.id(jwt)).stream().map(ProjectResponse::from).toList();
    }

    @PostMapping
    ResponseEntity<ProjectResponse> create(@AuthenticationPrincipal Jwt jwt,
                                           @Valid @RequestBody CreateProjectRequest request) {
        Project project = projectService.create(CurrentUser.id(jwt), request.name());
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(project.getId()).toUri();
        return ResponseEntity.created(location).body(ProjectResponse.from(project));
    }

    @GetMapping("/{id}")
    ProjectResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return ProjectResponse.from(projectService.get(CurrentUser.id(jwt), id));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        projectService.delete(CurrentUser.id(jwt), id);
        return ResponseEntity.noContent().build();
    }

    record CreateProjectRequest(@NotBlank @Size(max = 100) String name) {
    }

    record ProjectResponse(UUID id, String name, Instant createdAt) {

        static ProjectResponse from(Project project) {
            return new ProjectResponse(project.getId(), project.getName(), project.getCreatedAt());
        }
    }
}
