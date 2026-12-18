package io.github.adicefo.tracewell.ingest;

import io.github.adicefo.tracewell.apikey.AuthenticatedApiKey;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class IngestController {

    private final IngestService ingestService;

    IngestController(IngestService ingestService) {
        this.ingestService = ingestService;
    }

    /**
     * 202, not 201: the entries are queued, not yet stored. They become queryable after the next flush.
     * The principal comes from the {@code X-API-Key} header (see {@code SecurityConfig}).
     */
    @PostMapping(path = "/api/ingest", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    IngestResponse ingest(@AuthenticationPrincipal AuthenticatedApiKey key,
                          @Valid @RequestBody IngestRequest request) {
        return new IngestResponse(ingestService.ingest(key, request.entries()));
    }

    record IngestResponse(int accepted) {
    }
}
