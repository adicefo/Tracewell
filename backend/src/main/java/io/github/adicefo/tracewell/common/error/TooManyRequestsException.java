package io.github.adicefo.tracewell.common.error;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 429 with a {@code Retry-After} header (seconds), so well-behaved clients such as the Logback appender
 * know when to try again. Rendered as problem details by {@link ApiExceptionHandler}'s base class.
 */
public class TooManyRequestsException extends ErrorResponseException {

    private final HttpHeaders headers = new HttpHeaders();

    public TooManyRequestsException(String detail, long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, detail),
                null);
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfterSeconds)));
    }

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }
}
