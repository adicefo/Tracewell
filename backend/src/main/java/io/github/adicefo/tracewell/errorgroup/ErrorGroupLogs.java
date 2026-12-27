package io.github.adicefo.tracewell.errorgroup;

import io.github.adicefo.tracewell.query.LogEntry;
import java.util.List;

/**
 * One page of a group's entries, newest first. The group comes along on every page, so the drill-down view
 * can show its title and current counts (also after a reload) without a separate request.
 *
 * @param nextCursor pass as {@code cursor} for the next (older) page; {@code null} on the last page
 */
record ErrorGroupLogs(ErrorGroup group, List<LogEntry> items, String nextCursor) {
}
