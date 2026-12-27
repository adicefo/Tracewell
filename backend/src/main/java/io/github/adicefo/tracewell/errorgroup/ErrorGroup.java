package io.github.adicefo.tracewell.errorgroup;

import java.time.Instant;
import java.util.UUID;

/**
 * One error group as returned to the UI. The fingerprint itself stays internal.
 *
 * @param firstSeen       event time of the oldest occurrence
 * @param lastSeen        event time of the newest occurrence
 * @param occurrenceCount every occurrence since the group was created, including entries retention has deleted
 */
record ErrorGroup(UUID id, String title, Instant firstSeen, Instant lastSeen, long occurrenceCount) {
}
