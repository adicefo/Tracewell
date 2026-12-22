package io.github.adicefo.tracewell.logback;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for {@code POST /api/ingest}: records every request and answers 202, or the scripted
 * responses queued with {@link #respond}. Requests are parsed with Jackson, as the real server does.
 */
final class FakeTracewell implements AutoCloseable {

    record Request(String apiKey, String contentType, int bodyBytes, JsonNode body) {
        List<JsonNode> entries() {
            List<JsonNode> entries = new ArrayList<>();
            body.get("entries").forEach(entries::add);
            return entries;
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<Map.Entry<Integer, String>> scripted = new ConcurrentLinkedQueue<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile CountDownLatch hold;

    FakeTracewell() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/api/ingest", this::handle);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** The next request gets this status (and Retry-After seconds, if not null) instead of 202. */
    FakeTracewell respond(int status, String retryAfter) {
        scripted.add(Map.entry(status, retryAfter == null ? "" : retryAfter));
        return this;
    }

    /** Requests wait until {@link #release} is called, like a server that hangs. */
    void hang() {
        hold = new CountDownLatch(1);
    }

    void release() {
        if (hold != null) {
            hold.countDown();
        }
    }

    /** Every request that reached the server, whatever it was answered. */
    int attempts() {
        return attempts.get();
    }

    /** The requests answered 202. */
    List<Request> requests() {
        return requests;
    }

    List<JsonNode> entries() {
        List<JsonNode> entries = new ArrayList<>();
        requests.forEach(request -> entries.addAll(request.entries()));
        return entries;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            attempts.incrementAndGet();
            CountDownLatch latch = hold;
            if (latch != null) {
                latch.await();
            }
            Map.Entry<Integer, String> response = scripted.poll();
            int status = response == null ? 202 : response.getKey();
            if (status == 202) {
                requests.add(new Request(exchange.getRequestHeaders().getFirst("X-API-Key"),
                        exchange.getRequestHeaders().getFirst("Content-Type"), body.length, JSON.readTree(body)));
            }
            if (response != null && !response.getValue().isEmpty()) {
                exchange.getResponseHeaders().add("Retry-After", response.getValue());
            }
            exchange.sendResponseHeaders(status, -1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        release();
        server.stop(0);
        executor.shutdownNow();
    }
}
