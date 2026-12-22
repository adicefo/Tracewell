package io.github.adicefo.tracewell.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sends log events to Tracewell ({@code POST <url>/api/ingest}) in batches, from a background thread.
 *
 * <pre>{@code
 * <appender name="TRACEWELL" class="io.github.adicefo.tracewell.logback.TracewellAppender">
 *   <url>http://localhost:8080</url>
 *   <apiKey>${TRACEWELL_API_KEY}</apiKey>
 *   <service>checkout</service>
 * </appender>
 * }</pre>
 *
 * <p>The host application always comes first. Logging never waits for the network: {@link #append}
 * only puts the event into a bounded buffer, and when the buffer is full the event is dropped and
 * counted. A batch that cannot be delivered after {@code maxRetries} retries is dropped too. Problems
 * are reported as Logback status warnings (add {@code OnWarnConsoleStatusListener} to see them),
 * never as exceptions, and never with log content or the API key. A missing {@code url} or
 * {@code apiKey} leaves the appender inactive instead of failing the application's startup.
 *
 * <p>Events still buffered are sent when the appender stops, for up to {@code shutdownTimeoutMillis}.
 * Spring Boot stops Logback on shutdown; plain Logback needs {@code <shutdownHook/>} in its config.
 */
public class TracewellAppender extends UnsynchronizedAppenderBase<ILoggingEvent> {

    /** The server's default limit on entries per request. */
    static final int MAX_BATCH_SIZE = 500;
    private static final byte[] BATCH_START = "{\"entries\":[".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BATCH_END = "]}".getBytes(StandardCharsets.UTF_8);
    private static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(1);
    private static final Duration DROP_REPORT_INTERVAL = Duration.ofMinutes(1);
    // Put into the queue by stop() so a sender waiting for (more) events notices at once.
    private static final ILoggingEvent WAKE_UP = new LoggingEvent();

    private String url;
    private String apiKey;
    private String service;
    private int queueSize = 10_000;
    private int batchSize = MAX_BATCH_SIZE;
    // Under the server's 1 MB (1,048,576 bytes) body limit, so a full batch is never answered with 413.
    private int maxBatchBytes = 1_000_000;
    private long flushIntervalMillis = 1_000;
    private int maxRetries = 3;
    private long retryDelayMillis = 1_000;
    private long timeoutMillis = 10_000;
    private long shutdownTimeoutMillis = 5_000;
    private boolean includeMdc = true;

    private final AtomicLong droppedEvents = new AtomicLong();
    private final AtomicLong bufferOverflows = new AtomicLong();
    private long reportedOverflows;
    private long lastOverflowReport;

    private BlockingQueue<ILoggingEvent> queue;
    private IngestClient client;
    private Thread sender;
    private CountDownLatch stopSignal;
    private volatile boolean running;
    // An event too large for the batch being built; it starts the next one.
    private byte[] carriedEntry;
    // Size of the batch being sent, so stop() can count it as lost if it has to interrupt the sender.
    private volatile int sending;

    @Override
    public void start() {
        if (isStarted()) {
            return;
        }
        String problem = configurationProblem();
        if (problem != null) {
            // A warning, not an error: Spring Boot fails startup on Logback errors, and a missing
            // monitoring key must not take the application down.
            addWarn("Tracewell appender [" + getName() + "] is disabled: " + problem);
            return;
        }
        URI ingestUri = URI.create(url.strip().replaceAll("/+$", "") + "/api/ingest");
        queue = new ArrayBlockingQueue<>(queueSize);
        client = new IngestClient(ingestUri, apiKey.strip(), Duration.ofMillis(timeoutMillis));
        stopSignal = new CountDownLatch(1);
        running = true;
        sender = new Thread(this::sendLoop, "tracewell-appender-" + getName());
        // Daemon: an unreachable Tracewell server must never keep the application from exiting.
        sender.setDaemon(true);
        sender.start();
        super.start();
    }

    private String configurationProblem() {
        if (url == null || url.isBlank()) {
            return "url is not set";
        }
        if (apiKey == null || apiKey.isBlank()) {
            return "apiKey is not set";
        }
        try {
            URI uri = URI.create(url.strip());
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null) {
                return "url must be an http(s) URL such as http://localhost:8080";
            }
        } catch (IllegalArgumentException e) {
            return "url must be an http(s) URL such as http://localhost:8080";
        }
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            return "batchSize must be between 1 and " + MAX_BATCH_SIZE;
        }
        if (queueSize < 1 || maxBatchBytes < 1024 || flushIntervalMillis < 1 || maxRetries < 0
                || retryDelayMillis < 0 || timeoutMillis < 1 || shutdownTimeoutMillis < 0) {
            return "queueSize, flushIntervalMillis and timeoutMillis must be positive, maxBatchBytes at least 1024, "
                    + "maxRetries, retryDelayMillis and shutdownTimeoutMillis not negative";
        }
        return null;
    }

    @Override
    protected void append(ILoggingEvent event) {
        // Anything logged while sending (e.g. by the HTTP stack) would be sent again and could loop forever.
        if (Thread.currentThread() == sender) {
            return;
        }
        // Captures the formatted message, thread name and MDC now, while they still belong to this event.
        event.prepareForDeferredProcessing();
        if (!queue.offer(event)) {
            droppedEvents.incrementAndGet();
            bufferOverflows.incrementAndGet();
        }
    }

    @Override
    public void stop() {
        if (!isStarted()) {
            return;
        }
        super.stop();
        running = false;
        stopSignal.countDown();
        // When the queue is full the sender is not waiting anyway.
        queue.offer(WAKE_UP);
        try {
            sender.join(shutdownTimeoutMillis);
            if (sender.isAlive()) {
                sender.interrupt();
                // Aborts a request in flight; the sender then drops what is left (counted there) and ends.
                client.shutdown();
                sender.join(1_000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        client.shutdown();
        reportOverflows(true);
        queue.remove(WAKE_UP);
        // Whatever the sender did not get to (it has ended, so these fields are stable).
        int lost = queue.size() + (carriedEntry != null ? 1 : 0) + sending;
        if (lost > 0) {
            droppedEvents.addAndGet(lost);
            addWarn("Tracewell appender [" + getName() + "] stopped with " + lost + " log events not sent");
        }
    }

    /** Events that never reached Tracewell: buffer full, delivery failed, or still buffered at shutdown. */
    public long getDroppedEvents() {
        return droppedEvents.get();
    }

    private void sendLoop() {
        try {
            while (running || !queue.isEmpty() || carriedEntry != null) {
                try {
                    List<byte[]> batch = nextBatch();
                    if (!batch.isEmpty()) {
                        sending = batch.size();
                        send(batch);
                        sending = 0;
                    }
                    reportOverflows(false);
                } catch (RuntimeException e) {
                    droppedEvents.addAndGet(sending);
                    sending = 0;
                    // The sender thread must survive anything; losing it would silently stop all logging to Tracewell.
                    addWarn("Tracewell appender [" + getName() + "] failed to send a batch", e);
                }
            }
        } catch (InterruptedException e) {
            // stop() ran out of time: whatever is left is counted as lost there.
        }
    }

    /**
     * Waits up to flushIntervalMillis for the first event, then collects more until the batch is full
     * (by count or bytes) or flushIntervalMillis has passed since the first one.
     */
    private List<byte[]> nextBatch() throws InterruptedException {
        List<byte[]> batch = new ArrayList<>();
        int bytes = BATCH_START.length + BATCH_END.length;
        if (carriedEntry != null) {
            batch.add(carriedEntry);
            bytes += carriedEntry.length;
            carriedEntry = null;
        } else {
            ILoggingEvent first = take(TimeUnit.MILLISECONDS.toNanos(flushIntervalMillis));
            if (first == null) {
                return batch;
            }
            byte[] entry = EntryJson.toJson(first, service, includeMdc);
            batch.add(entry);
            bytes += entry.length;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(flushIntervalMillis);
        while (batch.size() < batchSize) {
            ILoggingEvent event = take(deadline - System.nanoTime());
            if (event == null) {
                break;
            }
            byte[] entry = EntryJson.toJson(event, service, includeMdc);
            if (bytes + 1 + entry.length > maxBatchBytes) {
                carriedEntry = entry;
                break;
            }
            batch.add(entry);
            bytes += 1 + entry.length;
        }
        return batch;
    }

    /**
     * The next event, waiting up to the timeout; null when none came or stop() woke the sender up.
     * While stopping it never waits: what is there gets sent instead of waiting for a fuller batch.
     */
    private ILoggingEvent take(long timeoutNanos) throws InterruptedException {
        ILoggingEvent event = running ? queue.poll(timeoutNanos, TimeUnit.NANOSECONDS) : queue.poll();
        return event == WAKE_UP ? null : event;
    }

    private void send(List<byte[]> batch) throws InterruptedException {
        byte[] body = body(batch);
        for (int retry = 0; ; retry++) {
            IngestClient.Outcome outcome = client.send(body);
            switch (outcome.result()) {
                case SENT -> {
                    return;
                }
                case REJECTED -> {
                    dropBatch(batch, "Tracewell answered HTTP " + outcome.status() + rejectionHint(outcome.status()));
                    return;
                }
                case RETRY -> {
                    String reason = outcome.status() == 0 ? outcome.error() : "HTTP " + outcome.status();
                    if (retry >= maxRetries || !running) {
                        dropBatch(batch, reason + ", gave up after " + (retry + 1) + " attempts");
                        return;
                    }
                    // Returns early when the appender stops; the loop then drops the batch instead of waiting.
                    stopSignal.await(retryDelay(retry, outcome.retryAfter()).toMillis(), TimeUnit.MILLISECONDS);
                }
            }
        }
    }

    private static String rejectionHint(int status) {
        return switch (status) {
            case 401 -> " (unknown or revoked API key)";
            case 413 -> " (batch too large; lower maxBatchBytes)";
            default -> "";
        };
    }

    /** The server's Retry-After when it gives one, else exponential backoff; capped either way. */
    private Duration retryDelay(int retry, Duration retryAfter) {
        Duration delay = retryAfter != null ? retryAfter : Duration.ofMillis(retryDelayMillis).multipliedBy(1L << Math.min(retry, 10));
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    private void dropBatch(List<byte[]> batch, String reason) {
        droppedEvents.addAndGet(batch.size());
        addWarn("Tracewell appender [" + getName() + "] dropped " + batch.size() + " log events: " + reason);
    }

    /**
     * Overflows can happen thousands of times a second, so they are summed up at most once a minute,
     * and a last time on stop ({@code now}).
     */
    private void reportOverflows(boolean now) {
        long overflows = bufferOverflows.get();
        long time = System.nanoTime();
        if (overflows > reportedOverflows && (now || lastOverflowReport == 0
                || time - lastOverflowReport >= DROP_REPORT_INTERVAL.toNanos())) {
            addWarn("Tracewell appender [" + getName() + "] buffer was full, dropped " + (overflows - reportedOverflows)
                    + " log events (queueSize " + queueSize + ")");
            reportedOverflows = overflows;
            lastOverflowReport = time;
        }
    }

    private static byte[] body(List<byte[]> batch) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(BATCH_START);
        for (int i = 0; i < batch.size(); i++) {
            if (i > 0) {
                body.write(',');
            }
            body.writeBytes(batch.get(i));
        }
        body.writeBytes(BATCH_END);
        return body.toByteArray();
    }

    /** Base URL of the Tracewell server, e.g. {@code http://localhost:8080}. Required. */
    public void setUrl(String url) {
        this.url = url;
    }

    /** The project's API key ({@code tw_...}). Required. */
    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    /** Sent as each entry's {@code service}, for the explorer's service filter. Optional. */
    public void setService(String service) {
        this.service = service;
    }

    /** Events buffered while waiting to be sent; more are dropped. Default 10,000. */
    public void setQueueSize(int queueSize) {
        this.queueSize = queueSize;
    }

    /** Most events per request, 1 to 500. Default 500. */
    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    /** Most bytes per request body. Default 1,000,000 (the server accepts up to 1 MB). */
    public void setMaxBatchBytes(int maxBatchBytes) {
        this.maxBatchBytes = maxBatchBytes;
    }

    /** How long a partly filled batch waits for more events. Default 1,000 ms. */
    public void setFlushIntervalMillis(long flushIntervalMillis) {
        this.flushIntervalMillis = flushIntervalMillis;
    }

    /** Retries for a batch after a network error, 429 or 5xx, before it is dropped. Default 3. */
    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    /** First retry delay, doubled for each further retry; a server Retry-After wins. Default 1,000 ms. */
    public void setRetryDelayMillis(long retryDelayMillis) {
        this.retryDelayMillis = retryDelayMillis;
    }

    /** Connect and request timeout. Default 10,000 ms. */
    public void setTimeoutMillis(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
    }

    /** How long stopping may take to send what is still buffered. Default 5,000 ms. */
    public void setShutdownTimeoutMillis(long shutdownTimeoutMillis) {
        this.shutdownTimeoutMillis = shutdownTimeoutMillis;
    }

    /** Send the MDC as the entry's properties (at most 20). Default true. */
    public void setIncludeMdc(boolean includeMdc) {
        this.includeMdc = includeMdc;
    }
}
