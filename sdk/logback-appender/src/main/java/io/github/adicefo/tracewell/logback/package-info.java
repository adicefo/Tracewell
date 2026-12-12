/**
 * Logback appender that batches log events and sends them to {@code POST /api/ingest}.
 * Implemented in phase 5; it must never block or crash the host application.
 */
package io.github.adicefo.tracewell.logback;
