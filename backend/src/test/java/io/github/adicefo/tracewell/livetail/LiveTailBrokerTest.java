package io.github.adicefo.tracewell.livetail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.adicefo.tracewell.livetail.LiveTailBroker.Registration;
import io.github.adicefo.tracewell.query.LogEntry;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Routing, buffering and limits without a connection: the streams' sender threads are never started. */
class LiveTailBrokerTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    private final LiveTailProperties properties = new LiveTailProperties(3, Duration.ofSeconds(15), 2, 3);
    private LiveTailBroker broker;

    @BeforeEach
    void startBroker() {
        broker = new LiveTailBroker(properties);
        broker.start();
    }

    @Test
    void entriesGoOnlyToStreamsOfTheirProject() {
        LiveTailStream own = registered(USER, PROJECT, Set.of());
        LiveTailStream other = registered(USER, UUID.randomUUID(), Set.of());

        broker.publish(PROJECT, entry("INFO"));

        assertThat(own.buffered()).isEqualTo(1);
        assertThat(other.buffered()).isZero();
    }

    @Test
    void levelFilterKeepsOnlyTheChosenLevels() {
        LiveTailStream errors = registered(USER, PROJECT, Set.of("ERROR", "FATAL"));

        broker.publish(PROJECT, entry("INFO"));
        broker.publish(PROJECT, entry("ERROR"));
        broker.publish(PROJECT, entry("FATAL"));

        assertThat(errors.buffered()).isEqualTo(2);
    }

    @Test
    void fullBufferDropsAndCountsInsteadOfBlocking() {
        LiveTailStream stream = registered(USER, PROJECT, Set.of());

        for (int i = 0; i < 5; i++) {
            broker.publish(PROJECT, entry("INFO"));
        }

        assertThat(stream.buffered()).isEqualTo(3);
        assertThat(stream.dropped()).isEqualTo(2);
    }

    @Test
    void perUserLimit() {
        registered(USER, PROJECT, Set.of());
        registered(USER, PROJECT, Set.of());

        assertThat(broker.register(stream(USER, PROJECT, Set.of()))).isEqualTo(Registration.LIMIT_REACHED);
        assertThat(broker.register(stream(UUID.randomUUID(), PROJECT, Set.of()))).isEqualTo(Registration.REGISTERED);
    }

    @Test
    void totalLimit() {
        for (int i = 0; i < 3; i++) {
            registered(UUID.randomUUID(), PROJECT, Set.of());
        }

        assertThat(broker.register(stream(UUID.randomUUID(), PROJECT, Set.of()))).isEqualTo(Registration.LIMIT_REACHED);
    }

    @Test
    void closingAStreamFreesItsPlaceAndStopsDelivery() {
        LiveTailStream first = registered(USER, PROJECT, Set.of());
        registered(USER, PROJECT, Set.of());

        first.close();
        first.close();

        assertThat(broker.openStreams()).isEqualTo(1);
        broker.publish(PROJECT, entry("INFO"));
        assertThat(first.buffered()).isZero();
        assertThat(broker.register(stream(USER, PROJECT, Set.of()))).isEqualTo(Registration.REGISTERED);
    }

    @Test
    void stopClosesEveryStreamAndRefusesNewOnes() {
        LiveTailStream a = registered(USER, PROJECT, Set.of());
        LiveTailStream b = registered(UUID.randomUUID(), UUID.randomUUID(), Set.of());

        broker.stop();

        assertThat(a.isClosed()).isTrue();
        assertThat(b.isClosed()).isTrue();
        assertThat(broker.openStreams()).isZero();
        assertThat(broker.register(stream(USER, PROJECT, Set.of()))).isEqualTo(Registration.STOPPED);
    }

    @Test
    void invalidSettingsFailStartup() {
        assertThatThrownBy(() -> new LiveTailProperties(0, Duration.ofSeconds(15), 5, 100))
                .hasMessageContaining("buffer-size");
        assertThatThrownBy(() -> new LiveTailProperties(500, Duration.ZERO, 5, 100))
                .hasMessageContaining("heartbeat");
    }

    private LiveTailStream registered(UUID user, UUID project, Set<String> levels) {
        LiveTailStream stream = stream(user, project, levels);
        assertThat(broker.register(stream)).isEqualTo(Registration.REGISTERED);
        return stream;
    }

    private LiveTailStream stream(UUID user, UUID project, Set<String> levels) {
        return new LiveTailStream(user, project, levels, Duration.ofMinutes(1), properties, broker::unregister);
    }

    private static LogEntry entry(String level) {
        return new LogEntry(1, Instant.now(), Instant.now(), level, null, null, "message", null, null, "{}");
    }
}
