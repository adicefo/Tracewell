/**
 * Logback appender that batches log events and sends them to Tracewell's {@code POST /api/ingest}.
 * See {@link io.github.adicefo.tracewell.logback.TracewellAppender}. It never blocks or crashes the
 * host application: when Tracewell is slow or down, events are dropped instead.
 */
package io.github.adicefo.tracewell.logback;
