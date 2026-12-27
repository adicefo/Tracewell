package io.github.adicefo.tracewell.errorgroup;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ErrorGroupCursorTest {

    @Test
    void roundTripsWithMicrosecondPrecision() {
        ErrorGroupCursor cursor = new ErrorGroupCursor(Instant.parse("2026-01-01T12:00:00.123456Z"), UUID.randomUUID());

        assertThat(ErrorGroupCursor.decode(cursor.encode())).contains(cursor);
        // Usable in a query string as is.
        assertThat(cursor.encode()).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void roundTripsTimestampsBeforeTheEpoch() {
        ErrorGroupCursor cursor = new ErrorGroupCursor(Instant.parse("1969-12-31T23:59:59.5Z"), new UUID(-1, -1));

        assertThat(ErrorGroupCursor.decode(cursor.encode())).contains(cursor);
    }

    @Test
    void rejectsValuesThatAreNotCursors() {
        assertThat(ErrorGroupCursor.decode("not a cursor!")).isEmpty();
        assertThat(ErrorGroupCursor.decode("AAAA")).isEmpty();
        // A log cursor (20 bytes) must not pass for a group cursor.
        byte[] logCursor = ByteBuffer.allocate(20).putLong(1).putInt(0).putLong(1).array();
        assertThat(ErrorGroupCursor.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(logCursor))).isEmpty();
    }

    @Test
    void rejectsTimestampsOutsideWhatPostgreSqlCanStore() {
        // Otherwise the query fails in the database and the client sees a 500 instead of a 400.
        assertThat(ErrorGroupCursor.decode(raw(Long.MAX_VALUE, 0))).isEmpty();
        assertThat(ErrorGroupCursor.decode(raw(Long.MIN_VALUE, 0))).isEmpty();
        assertThat(ErrorGroupCursor.decode(raw(1_000_000_000_000_000L, 0))).isEmpty();
    }

    private static String raw(long epochSecond, int nanos) {
        byte[] bytes = ByteBuffer.allocate(28).putLong(epochSecond).putInt(nanos).putLong(1).putLong(2).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
