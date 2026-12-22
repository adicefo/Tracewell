package io.github.adicefo.tracewell.logback;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Posts one batch to {@code /api/ingest} and says whether to retry it. Used by the sender thread only. */
final class IngestClient {

    enum Result {
        SENT,
        /** Worth sending again later: network error, timeout, 429 or 5xx. */
        RETRY,
        /** Sending it again cannot help: bad key (401), bad batch (400), too large (413). */
        REJECTED
    }

    /**
     * @param status     HTTP status, 0 when no response arrived
     * @param retryAfter the server's {@code Retry-After}, or null
     * @param error      what went wrong when no response arrived, or null
     */
    record Outcome(Result result, int status, Duration retryAfter, String error) {
    }

    private final URI uri;
    private final String apiKey;
    private final Duration timeout;
    private final HttpClient http;

    IngestClient(URI uri, String apiKey, Duration timeout) {
        this.uri = uri;
        this.apiKey = apiKey;
        this.timeout = timeout;
        // HTTP/1.1: over plain http the JDK would otherwise try an h2c upgrade first, which some proxies mishandle.
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
    }

    Outcome send(byte[] body) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-API-Key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<Void> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            return new Outcome(Result.RETRY, 0, null, e.toString());
        }
        int status = response.statusCode();
        Duration retryAfter = response.headers().firstValue("Retry-After").map(IngestClient::seconds).orElse(null);
        Result result;
        if (status >= 200 && status < 300) {
            result = Result.SENT;
        } else if (status == 408 || status == 429 || status >= 500) {
            result = Result.RETRY;
        } else {
            result = Result.REJECTED;
        }
        return new Outcome(result, status, retryAfter, null);
    }

    /** Drops open connections without waiting for a request in flight (unlike {@code close()}). */
    void shutdown() {
        http.shutdownNow();
    }

    /** Tracewell sends seconds; the HTTP-date form is ignored and the normal backoff applies. */
    private static Duration seconds(String value) {
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds >= 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
