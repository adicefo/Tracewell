package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LogEntryQueueTest {

    private final LogEntryQueue queue = new LogEntryQueue(5);

    @Test
    void acceptsBatchesUntilFullAndRejectsWholeBatches() {
        assertThat(queue.offerAll(entries(3))).isTrue();
        assertThat(queue.offerAll(entries(3))).isFalse();
        assertThat(queue.offerAll(entries(2))).isTrue();
        assertThat(queue.offerAll(entries(1))).isFalse();

        List<PendingLogEntry> drained = new ArrayList<>();
        assertThat(queue.drainTo(drained, 100)).isEqualTo(5);
    }

    @Test
    void spaceIsFreedOnlyAfterRelease() {
        queue.offerAll(entries(5));
        List<PendingLogEntry> taken = new ArrayList<>();
        queue.drainTo(taken, 5);
        assertThat(queue.isEmpty()).isTrue();

        // Taken by the writer but not written yet: still counts against the capacity.
        assertThat(queue.offerAll(entries(1))).isFalse();

        queue.release(taken.size());
        assertThat(queue.offerAll(entries(5))).isTrue();
    }

    private static List<PendingLogEntry> entries(int count) {
        PendingLogEntry entry = new PendingLogEntry(UUID.randomUUID(), Instant.now(), Instant.now(), "INFO",
                null, null, "message", null, null, "{}", null);
        return Collections.nCopies(count, entry);
    }
}
