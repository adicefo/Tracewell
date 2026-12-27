package io.github.adicefo.tracewell.errorgroup;

import io.github.adicefo.tracewell.auth.CurrentUser;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}/error-groups")
class ErrorGroupController {

    private final ErrorGroupService errorGroupService;

    ErrorGroupController(ErrorGroupService errorGroupService) {
        this.errorGroupService = errorGroupService;
    }

    @GetMapping
    ErrorGroupPage list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId,
                        @Valid @ModelAttribute ErrorGroupPageRequest request) {
        return errorGroupService.list(CurrentUser.id(jwt), projectId, request);
    }

    @GetMapping("/{groupId}/logs")
    ErrorGroupLogs logs(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId, @PathVariable UUID groupId,
                        @Valid @ModelAttribute ErrorGroupPageRequest request) {
        return errorGroupService.logs(CurrentUser.id(jwt), projectId, groupId, request);
    }
}
