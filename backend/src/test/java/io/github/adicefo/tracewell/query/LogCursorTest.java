package io.github.adicefo.tracewell.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class LogCursorTest {

    @Test
    void roundTripsWithMicrosecondPrecision() {
        LogCursor cursor = new LogCursor(Instant.parse("2026-01-01T12:00:00.123456Z"), 42);

        assertThat(LogCursor.decode(cursor.encode())).contains(cursor);
        // Usable in a query string as is.
        assertThat(cursor.encode()).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void roundTripsTimestampsBeforeTheEpoch() {
        LogCursor cursor = new LogCursor(Instant.parse("1969-12-31T23:59:59.5Z"), Long.MAX_VALUE);

        assertThat(LogCursor.decode(cursor.encode())).contains(cursor);
    }

    @Test
    void rejectsAnythingElse() {
        assertThat(LogCursor.decode("not a cursor!")).isEmpty();
        assertThat(LogCursor.decode("AAAA")).isEmpty();
        byte[] impossibleInstant = ByteBuffer.allocate(20).putLong(Long.MAX_VALUE).putInt(-1).putLong(1).array();
        assertThat(LogCursor.decode(Base64.getUrlEncoder().encodeToString(impossibleInstant))).isEmpty();
    }
}
