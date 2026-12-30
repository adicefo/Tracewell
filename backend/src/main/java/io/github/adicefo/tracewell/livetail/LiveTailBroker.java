package io.github.adicefo.tracewell.livetail;

import io.github.adicefo.tracewell.query.LogEntry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Hands every written log entry to the open live tail streams of its project. In memory and per instance:
 * with more than one backend instance, a stream only sees the entries its own instance wrote.
 */
@Component
public class LiveTailBroker implements SmartLifecycle {

    /** Read without locking on every published entry; changed only under {@code this}. */
    private final Map<UUID, Set<LiveTailStream>> streamsByProject = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> streamsPerUser = new HashMap<>();
    private final LiveTailProperties properties;
    private int openStreams;
    private boolean running;

    public LiveTailBroker(LiveTailProperties properties) {
        this.properties = properties;
    }

    /**
     * Called by the log writer after the entry is committed, so a stream only shows what the explorer can
     * find too. Never blocks: a full stream buffer drops the entry and counts it.
     */
    public void publish(UUID projectId, LogEntry entry) {
        Set<LiveTailStream> streams = streamsByProject.get(projectId);
        if (streams != null) {
            for (LiveTailStream stream : streams) {
                stream.offer(entry);
            }
        }
    }

    enum Registration { REGISTERED, LIMIT_REACHED, STOPPED }

    synchronized Registration register(LiveTailStream stream) {
        if (!running) {
            return Registration.STOPPED;
        }
        int ofUser = streamsPerUser.getOrDefault(stream.userId(), 0);
        if (openStreams >= properties.maxStreams() || ofUser >= properties.maxStreamsPerUser()) {
            return Registration.LIMIT_REACHED;
        }
        streamsPerUser.put(stream.userId(), ofUser + 1);
        openStreams++;
        streamsByProject.computeIfAbsent(stream.projectId(), id -> ConcurrentHashMap.newKeySet()).add(stream);
        return Registration.REGISTERED;
    }

    /** The stream's close callback; a stream that was never registered is ignored. */
    synchronized void unregister(LiveTailStream stream) {
        Set<LiveTailStream> streams = streamsByProject.get(stream.projectId());
        if (streams == null || !streams.remove(stream)) {
            return;
        }
        if (streams.isEmpty()) {
            streamsByProject.remove(stream.projectId());
        }
        streamsPerUser.computeIfPresent(stream.userId(), (user, count) -> count > 1 ? count - 1 : null);
        openStreams--;
    }

    synchronized int openStreams() {
        return openStreams;
    }

    @Override
    public synchronized void start() {
        running = true;
    }

    /**
     * Stops before the web server's graceful shutdown (higher phases stop first), which would otherwise wait
     * for every open stream until its timeout. Clients see the stream end and reconnect to another instance
     * or after the restart.
     */
    @Override
    public void stop() {
        List<LiveTailStream> streams;
        synchronized (this) {
            running = false;
            streams = streamsByProject.values().stream().flatMap(Set::stream).toList();
        }
        // Outside the lock: close() calls unregister().
        streams.forEach(LiveTailStream::close);
    }

    @Override
    public synchronized boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE;
    }
}
