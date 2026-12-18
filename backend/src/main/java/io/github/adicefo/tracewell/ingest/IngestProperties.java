package io.github.adicefo.tracewell.ingest;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code tracewell.ingest.*}: limits for {@code POST /api/ingest} and the queue between it and the database.
 *
 * @param maxBodySize         larger request bodies get 413
 * @param maxBatchSize        most entries in one request
 * @param maxMessageLength    messages are cut to this many characters
 * @param maxStackTraceLength stack traces are cut to this many characters
 * @param maxProperties       most custom properties per entry
 * @param queueCapacity       entries accepted but not yet written; when full, requests get 429
 * @param flushSize           the writer inserts as soon as it has this many entries...
 * @param flushInterval       ...or this long after the oldest waiting entry arrived
 * @param rateLimit           requests per API key
 */
@ConfigurationProperties("tracewell.ingest")
public record IngestProperties(
        @DefaultValue("1MB") DataSize maxBodySize,
        @DefaultValue("500") int maxBatchSize,
        @DefaultValue("32768") int maxMessageLength,
        @DefaultValue("65536") int maxStackTraceLength,
        @DefaultValue("20") int maxProperties,
        @DefaultValue("10000") int queueCapacity,
        @DefaultValue("500") int flushSize,
        @DefaultValue("1s") Duration flushInterval,
        @DefaultValue RateLimit rateLimit) {

    public IngestProperties {
        requirePositive("max-body-size", maxBodySize.toBytes());
        requirePositive("max-batch-size", maxBatchSize);
        requirePositive("max-message-length", maxMessageLength);
        requirePositive("max-stack-trace-length", maxStackTraceLength);
        requirePositive("max-properties", maxProperties);
        requirePositive("flush-size", flushSize);
        requirePositive("flush-interval", flushInterval.toMillis());
        // A batch is queued whole or not at all, so a queue smaller than one batch could never accept it.
        if (queueCapacity < maxBatchSize) {
            throw new IllegalArgumentException("tracewell.ingest.queue-capacity must be at least max-batch-size");
        }
    }

    /**
     * Token bucket per API key, counted in requests: bursts up to {@code capacity}, then
     * {@code refillTokens} new requests every {@code refillPeriod}.
     */
    public record RateLimit(
            @DefaultValue("100") int capacity,
            @DefaultValue("20") int refillTokens,
            @DefaultValue("1s") Duration refillPeriod) {

        public RateLimit {
            requirePositive("rate-limit.capacity", capacity);
            requirePositive("rate-limit.refill-tokens", refillTokens);
            requirePositive("rate-limit.refill-period", refillPeriod.toMillis());
        }
    }

    private static void requirePositive(String name, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException("tracewell.ingest." + name + " must be positive");
        }
    }
}
