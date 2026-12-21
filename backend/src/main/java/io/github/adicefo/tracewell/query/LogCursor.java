package io.github.adicefo.tracewell.query;

import java.nio.ByteBuffer;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Position of the last entry of a page in the (timestamp, id) sort order. Encoded so clients treat it as
 * opaque, but not signed: it only says where to continue. The project scope is applied to every query
 * regardless, so a forged or borrowed cursor can't reach another project's entries.
 */
record LogCursor(Instant timestamp, long id) {

    private static final int BYTES = Long.BYTES + Integer.BYTES + Long.BYTES;

    static LogCursor after(LogEntry entry) {
        return new LogCursor(entry.timestamp(), entry.id());
    }

    String encode() {
        byte[] bytes = ByteBuffer.allocate(BYTES)
                .putLong(timestamp.getEpochSecond()).putInt(timestamp.getNano()).putLong(id)
                .array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Empty when the value was not produced by {@link #encode()}. */
    static Optional<LogCursor> decode(String value) {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != BYTES) {
                return Optional.empty();
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return Optional.of(new LogCursor(
                    Instant.ofEpochSecond(buffer.getLong(), buffer.getInt()), buffer.getLong()));
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException e) {
            return Optional.empty();
        }
    }
}
