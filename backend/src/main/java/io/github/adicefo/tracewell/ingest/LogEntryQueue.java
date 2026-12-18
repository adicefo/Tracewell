package io.github.adicefo.tracewell.ingest;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Bounded buffer between the ingest endpoint and {@link LogBatchWriter}.
 * <p>
 * Capacity is tracked with a semaphore instead of a bounded queue for two reasons: a batch is accepted
 * whole or not at all (a client retrying after 429 never creates duplicates), and space is only given
 * back by {@link #release} once the writer has finished with the entries, so the capacity limits
 * everything that is held in memory, not just what is still waiting.
 */
@Component
class LogEntryQueue {

    private final Semaphore space;
    private final BlockingQueue<PendingLogEntry> entries = new LinkedBlockingQueue<>();

    @Autowired
    LogEntryQueue(IngestProperties properties) {
        this(properties.queueCapacity());
    }

    LogEntryQueue(int capacity) {
        this.space = new Semaphore(capacity);
    }

    /** Never blocks: returns false at once when there is no room for the whole batch. */
    boolean offerAll(List<PendingLogEntry> batch) {
        if (!space.tryAcquire(batch.size())) {
            return false;
        }
        entries.addAll(batch);
        return true;
    }

    PendingLogEntry poll(long timeout, TimeUnit unit) throws InterruptedException {
        return entries.poll(timeout, unit);
    }

    int drainTo(Collection<PendingLogEntry> target, int maxEntries) {
        return entries.drainTo(target, maxEntries);
    }

    /** Called by the writer for every entry it took, whether the insert worked or not. */
    void release(int count) {
        space.release(count);
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }
}
