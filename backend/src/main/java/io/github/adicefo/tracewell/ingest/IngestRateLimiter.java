package io.github.adicefo.tracewell.ingest;

import io.github.adicefo.tracewell.common.error.TooManyRequestsException;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * One in-memory token bucket per API key. Buckets live until restart; there is at most one per key
 * that has sent logs since then, so the map stays small. With several backend instances each one
 * would count separately, which is acceptable for a single-node, self-hosted tool.
 */
@Component
class IngestRateLimiter {

    private final IngestProperties.RateLimit limit;
    private final Map<UUID, Bucket> buckets = new ConcurrentHashMap<>();

    IngestRateLimiter(IngestProperties properties) {
        this.limit = properties.rateLimit();
    }

    /** Takes one request from the key's bucket, or throws 429 with the time until the next one is available. */
    void acquire(UUID keyId) {
        ConsumptionProbe probe = buckets.computeIfAbsent(keyId, id -> newBucket()).tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfterSeconds = TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1;
            throw new TooManyRequestsException("Rate limit exceeded for this API key", retryAfterSeconds);
        }
    }

    private Bucket newBucket() {
        return Bucket.builder()
                .addLimit(bandwidth -> bandwidth
                        .capacity(limit.capacity())
                        .refillGreedy(limit.refillTokens(), limit.refillPeriod()))
                .build();
    }
}
