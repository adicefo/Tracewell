package io.github.adicefo.tracewell.query;

import java.util.List;

/** @param nextCursor pass as {@code cursor} to get the next (older) page; {@code null} on the last page */
public record LogPage(List<LogEntry> items, String nextCursor) {
}
