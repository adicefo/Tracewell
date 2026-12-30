package io.github.adicefo.tracewell.livetail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.adicefo.tracewell.livetail.LiveTailBroker.Registration;
import io.github.adicefo.tracewell.query.LogEntry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Edge cases of a stream and the broker around it. The sender threads are never started, so nothing here
 * depends on timing except the deliberate races.
 */
class LiveTailStreamTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    private final LiveTailProperties properties = new LiveTailProperties(2, Duration.ofSeconds(15), 1000, 1000);

    @Test
    void offerAfterCloseIsIgnoredAndNotCountedAsDropped() {
        LiveTailStream stream = stream(new AtomicInteger());
        stream.offer(entry("INFO"));
        stream.offer(entry("INFO"));
        stream.close();

        // The buffer was full when it closed: a late entry must not show up as "dropped" either.
        stream.offer(entry("INFO"));

        assertThat(stream.buffered()).isZero();
        assertThat(stream.dropped()).isZero();
        assertThat(stream.isClosed()).isTrue();
    }

    @Test
    void closeCallsOnCloseExactlyOnceEvenFromManyThreadsAtOnce() throws Exception {
        AtomicInteger closed = new AtomicInteger();
        LiveTailStream stream = stream(closed);
        int threads = 16;
        CountDownLatch go = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                done.add(pool.submit(() -> {
                    go.await();
                    stream.close();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> future : done) {
                future.get(10, TimeUnit.SECONDS);
            }
        }

        assertThat(closed).hasValue(1);
    }

    @Test
    void unregisteringAStreamThatWasNeverRegisteredChangesNothing() {
        LiveTailBroker broker = startedBroker();
        LiveTailStream registered = new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), properties,
                broker::unregister);
        assertThat(broker.register(registered)).isEqualTo(Registration.REGISTERED);
        LiveTailStream stranger = new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), properties,
                broker::unregister);

        broker.unregister(stranger);
        stranger.close();

        // Same user and project as the registered one: its slot and its delivery must be untouched.
        assertThat(broker.openStreams()).isEqualTo(1);
        broker.publish(PROJECT, entry("INFO"));
        assertThat(registered.buffered()).isEqualTo(1);
    }

    @Test
    void streamsOpenedAfterStopAreNeverRegisteredSoTheirCloseIsHarmless() {
        LiveTailBroker broker = startedBroker();
        broker.stop();
        LiveTailStream refused = new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), properties,
                broker::unregister);

        assertThat(broker.register(refused)).isEqualTo(Registration.STOPPED);
        refused.close();

        assertThat(broker.openStreams()).isZero();
    }

    @Test
    void publishingWhileStreamsComeAndGoNeitherFailsNorLosesCount() throws Exception {
        LiveTailBroker broker = startedBroker();
        int workers = 4;
        int rounds = 300;
        // Kept open for the whole run; they must see every entry that is published for their project.
        List<LiveTailStream> steady = new ArrayList<>();
        LiveTailProperties big = new LiveTailProperties(100_000, Duration.ofSeconds(15), 1000, 1000);
        for (int i = 0; i < 3; i++) {
            LiveTailStream stream = new LiveTailStream(UUID.randomUUID(), PROJECT, Set.of(), Duration.ofMinutes(1), big,
                    broker::unregister);
            assertThat(broker.register(stream)).isEqualTo(Registration.REGISTERED);
            steady.add(stream);
        }
        int published = 5000;
        CountDownLatch go = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(workers + 1)) {
            List<Future<?>> done = new ArrayList<>();
            done.add(pool.submit(() -> {
                go.await();
                for (int i = 0; i < published; i++) {
                    broker.publish(PROJECT, entry("INFO"));
                }
                return null;
            }));
            for (int w = 0; w < workers; w++) {
                done.add(pool.submit(() -> {
                    go.await();
                    for (int i = 0; i < rounds; i++) {
                        LiveTailStream stream = new LiveTailStream(UUID.randomUUID(), PROJECT, Set.of(),
                                Duration.ofMinutes(1), properties, broker::unregister);
                        assertThat(broker.register(stream)).isEqualTo(Registration.REGISTERED);
                        stream.close();
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> future : done) {
                future.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(broker.openStreams()).isEqualTo(steady.size());
        assertThat(steady).allSatisfy(stream -> {
            assertThat(stream.buffered()).isEqualTo(published);
            assertThat(stream.dropped()).isZero();
        });
        steady.forEach(LiveTailStream::close);
        assertThat(broker.openStreams()).isZero();
    }

    @Test
    void closedStreamsOfAUserFreeThePerUserSlotsAgain() {
        LiveTailProperties oneEach = new LiveTailProperties(2, Duration.ofSeconds(15), 1, 10);
        LiveTailBroker broker = new LiveTailBroker(oneEach);
        broker.start();
        LiveTailStream first = new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), oneEach, broker::unregister);
        LiveTailStream second = new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), oneEach, broker::unregister);
        assertThat(broker.register(first)).isEqualTo(Registration.REGISTERED);
        assertThat(broker.register(second)).isEqualTo(Registration.LIMIT_REACHED);

        first.close();

        assertThat(broker.register(second)).isEqualTo(Registration.REGISTERED);
    }

    @Test
    void limitsOfZeroOrLessFailStartup() {
        Duration heartbeat = Duration.ofSeconds(15);
        assertThatThrownBy(() -> new LiveTailProperties(500, heartbeat, 0, 100))
                .hasMessageContaining("max-streams-per-user");
        assertThatThrownBy(() -> new LiveTailProperties(500, heartbeat, 5, 0))
                .hasMessageContaining("max-streams");
        assertThatThrownBy(() -> new LiveTailProperties(-1, heartbeat, 5, 100))
                .hasMessageContaining("buffer-size");
        assertThatThrownBy(() -> new LiveTailProperties(500, Duration.ofNanos(1), 5, 100))
                .hasMessageContaining("heartbeat");
    }

    private LiveTailBroker startedBroker() {
        LiveTailBroker broker = new LiveTailBroker(properties);
        broker.start();
        return broker;
    }

    private LiveTailStream stream(AtomicInteger closed) {
        return new LiveTailStream(USER, PROJECT, Set.of(), Duration.ofMinutes(1), properties,
                stream -> closed.incrementAndGet());
    }

    private static LogEntry entry(String level) {
        return new LogEntry(1, Instant.now(), Instant.now(), level, null, null, "message", null, null, "{}");
    }
}
