package io.github.adicefo.tracewell.errorgroup;

import java.util.List;

/** @param nextCursor pass as {@code cursor} for the next page (groups seen less recently); {@code null} on the last page */
record ErrorGroupPage(List<ErrorGroup> items, String nextCursor) {
}
