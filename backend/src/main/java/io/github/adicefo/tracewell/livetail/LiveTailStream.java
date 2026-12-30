package io.github.adicefo.tracewell.livetail;

import io.github.adicefo.tracewell.query.LogEntry;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * One open live tail connection. The log writer only {@link #offer}s entries into a bounded buffer; a virtual
 * thread of its own writes them to the client, so a slow or stalled browser never holds up the writer.
 *
 * <p>Events: {@code log} (an entry, same JSON as the explorer, SSE id = entry id) and {@code dropped}
 * ({@code {"count": n}} entries that did not fit into the buffer since the last notice).
 */
final class LiveTailStream {

    private final UUID userId;
    private final UUID projectId;
    private final Set<String> levels;
    private final BlockingQueue<LogEntry> buffer;
    private final AtomicLong dropped = new AtomicLong();
    private final long heartbeatNanos;
    private final SseEmitter emitter;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Consumer<LiveTailStream> onClose;
    private volatile Thread sender;

    /**
     * @param levels   empty for all levels
     * @param lifetime the stream completes after this long (the remaining lifetime of the user's token)
     * @param onClose  called once, however the stream ends
     */
    LiveTailStream(UUID userId, UUID projectId, Set<String> levels, Duration lifetime, LiveTailProperties properties,
                   Consumer<LiveTailStream> onClose) {
        this.userId = userId;
        this.projectId = projectId;
        this.levels = Set.copyOf(levels);
        this.buffer = new ArrayBlockingQueue<>(properties.bufferSize());
        this.heartbeatNanos = properties.heartbeat().toNanos();
        this.onClose = onClose;
        this.emitter = new SseEmitter(lifetime.toMillis());
        // Timeout: the token has expired; the client reconnects with its current token (or is logged out).
        emitter.onTimeout(this::close);
        emitter.onCompletion(this::close);
        emitter.onError(error -> close());
    }

    UUID userId() {
        return userId;
    }

    UUID projectId() {
        return projectId;
    }

    SseEmitter emitter() {
        return emitter;
    }

    boolean isClosed() {
        return closed.get();
    }

    /** Entries waiting to be sent (for tests). */
    int buffered() {
        return buffer.size();
    }

    /** Entries dropped since the last {@code dropped} event (for tests). */
    long dropped() {
        return dropped.get();
    }

    /** Called on the log writer's thread: must never block. */
    void offer(LogEntry entry) {
        if (closed.get() || !(levels.isEmpty() || levels.contains(entry.level()))) {
            return;
        }
        if (!buffer.offer(entry)) {
            dropped.incrementAndGet();
        }
    }

    void start() {
        sender = Thread.ofVirtual().name("tracewell-live-tail").start(this::run);
    }

    /** Idempotent; safe from any thread, including the emitter's own callbacks. */
    void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        onClose.accept(this);
        buffer.clear();
        Thread current = sender;
        if (current != null && current != Thread.currentThread()) {
            current.interrupt();
        }
        emitter.complete();
    }

    private void run() {
        try {
            // Commits the response headers right away, so the client knows the stream is open.
            emitter.send(SseEmitter.event().comment("connected"));
            while (!closed.get()) {
                LogEntry entry = buffer.poll(heartbeatNanos, TimeUnit.NANOSECONDS);
                long lost = dropped.getAndSet(0);
                if (lost > 0) {
                    emitter.send(SseEmitter.event().name("dropped").data(Map.of("count", lost),
                            MediaType.APPLICATION_JSON));
                }
                if (entry != null) {
                    emitter.send(SseEmitter.event().name("log").id(Long.toString(entry.id()))
                            .data(entry, MediaType.APPLICATION_JSON));
                } else if (lost == 0) {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                }
            }
        } catch (InterruptedException e) {
            // close() was called.
        } catch (IOException | IllegalStateException e) {
            // The client went away, or the emitter completed (timeout) while we were sending.
        } finally {
            close();
        }
    }
}
