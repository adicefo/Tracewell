package io.github.adicefo.tracewell.livetail;

import io.github.adicefo.tracewell.auth.CurrentUser;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/projects/{projectId}/logs/stream")
class LiveTailController {

    private final LiveTailService liveTail;

    LiveTailController(LiveTailService liveTail) {
        this.liveTail = liveTail;
    }

    /**
     * Server-sent events with the project's entries as they are written. No {@code produces}: errors (404, 400,
     * 429) are still answered as problem JSON to a client that only accepts {@code text/event-stream}.
     */
    @GetMapping
    ResponseEntity<SseEmitter> stream(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID projectId,
                                      @RequestParam(required = false) List<String> level) {
        SseEmitter emitter = liveTail.open(CurrentUser.id(jwt), projectId, level, jwt.getExpiresAt());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                // Tells nginx-style reverse proxies not to buffer the stream.
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }
}
