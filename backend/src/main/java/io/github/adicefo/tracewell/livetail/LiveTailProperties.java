package io.github.adicefo.tracewell.livetail;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code tracewell.livetail.*}: limits for {@code GET /api/projects/{id}/logs/stream}.
 *
 * @param bufferSize        entries waiting to be sent to one stream; beyond that they are dropped (and counted)
 *                          instead of slowing down the log writer
 * @param heartbeat         a comment is sent after this long without entries, so proxies keep the connection
 *                          open and a closed connection is noticed
 * @param maxStreamsPerUser open streams per user (browser tabs); more get 429
 * @param maxStreams        open streams in total; more get 429
 */
@ConfigurationProperties("tracewell.livetail")
public record LiveTailProperties(
        @DefaultValue("500") int bufferSize,
        @DefaultValue("15s") Duration heartbeat,
        @DefaultValue("5") int maxStreamsPerUser,
        @DefaultValue("100") int maxStreams) {

    public LiveTailProperties {
        requirePositive("buffer-size", bufferSize);
        requirePositive("heartbeat", heartbeat.toMillis());
        requirePositive("max-streams-per-user", maxStreamsPerUser);
        requirePositive("max-streams", maxStreams);
    }

    private static void requirePositive(String name, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException("tracewell.livetail." + name + " must be positive");
        }
    }
}
