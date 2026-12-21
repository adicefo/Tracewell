package io.github.adicefo.tracewell.query;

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
@RequestMapping("/api/projects/{projectId}/logs")
class LogController {

    private final LogQueryService logQueryService;

    LogController(LogQueryService logQueryService) {
        this.logQueryService = logQueryService;
    }

    @GetMapping
    LogPage find(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId,
                 @Valid @ModelAttribute LogQueryRequest request) {
        return logQueryService.find(CurrentUser.id(jwt), projectId, request);
    }
}
