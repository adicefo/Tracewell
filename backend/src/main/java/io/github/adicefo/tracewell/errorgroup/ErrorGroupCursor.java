package io.github.adicefo.tracewell.errorgroup;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Position of the last group of a page in the (last_seen, id) sort order. Opaque but unsigned, like the log
 * cursor: every query is scoped to the project anyway, so a forged cursor reaches nothing new.
 * <p>
 * A group that gets a new occurrence while someone pages moves to the top of the list, so it can be missed on
 * later pages until the list is reloaded. That is fine for a list sorted by "last seen".
 */
record ErrorGroupCursor(Instant lastSeen, UUID id) {

    private static final int BYTES = Long.BYTES + Integer.BYTES + 2 * Long.BYTES;

    // Roughly the range of timestamptz: a forged cursor outside it would otherwise be a database error (500).
    private static final Instant MIN_TIMESTAMP = Instant.parse("-4711-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("+294276-12-31T00:00:00Z");

    static ErrorGroupCursor after(ErrorGroup group) {
        return new ErrorGroupCursor(group.lastSeen(), group.id());
    }

    String encode() {
        byte[] bytes = ByteBuffer.allocate(BYTES)
                .putLong(lastSeen.getEpochSecond()).putInt(lastSeen.getNano())
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                .array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Empty when the value was not produced by {@link #encode()}. */
    static Optional<ErrorGroupCursor> decode(String value) {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != BYTES) {
                return Optional.empty();
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            Instant lastSeen = Instant.ofEpochSecond(buffer.getLong(), buffer.getInt());
            if (lastSeen.isBefore(MIN_TIMESTAMP) || lastSeen.isAfter(MAX_TIMESTAMP)) {
                return Optional.empty();
            }
            return Optional.of(new ErrorGroupCursor(lastSeen, new UUID(buffer.getLong(), buffer.getLong())));
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException | BufferUnderflowException e) {
            return Optional.empty();
        }
    }
}
