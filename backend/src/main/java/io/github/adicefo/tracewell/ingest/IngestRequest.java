package io.github.adicefo.tracewell.ingest;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Body of {@code POST /api/ingest}. The batch size and property count limits are configurable,
 * so {@link IngestService} checks those; the fixed rules are annotations here.
 * There is deliberately no project field: the API key decides the project.
 */
public record IngestRequest(@NotEmpty List<@NotNull @Valid Entry> entries) {

    /**
     * @param timestamp event time; the server's receive time when missing
     * @param level     case-insensitive, stored upper-case
     */
    public record Entry(
            Instant timestamp,
            @NotBlank
            @Pattern(regexp = "(?i)TRACE|DEBUG|INFO|WARN|ERROR|FATAL",
                    message = "must be one of TRACE, DEBUG, INFO, WARN, ERROR, FATAL")
            String level,
            @Size(max = 200) String service,
            @Size(max = 500) String logger,
            @NotNull String message,
            @Size(max = 500) String exceptionClass,
            String stackTrace,
            Map<@NotBlank @Size(max = 100) String, @NotNull @Size(max = 1024) String> properties) {
    }
}
