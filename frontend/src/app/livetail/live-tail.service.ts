import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { Observable } from 'rxjs';
import { endExpiredSession } from '../core/auth/auth.interceptor';
import { AuthService } from '../core/auth/auth.service';
import { Level } from '../logs/log-filters';
import { LogEntry } from '../logs/log.service';
import { SseParser } from './sse-parser';

export type LiveTailMessage =
  | { type: 'open' }
  | { type: 'log'; entry: LogEntry }
  /** Entries the server skipped because this client did not read them fast enough. */
  | { type: 'dropped'; count: number };

/**
 * Reads `GET /api/projects/{id}/logs/stream` with `fetch`, not `EventSource`: EventSource cannot send
 * the `Authorization` header, and a token in the URL would end up in server and proxy access logs.
 * HttpClient is no option either: its progress events keep the whole response text in memory.
 */
@Injectable({ providedIn: 'root' })
export class LiveTailService {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /**
   * Emits `open` once the server accepted the stream, then its events. Completes when the server ends
   * the stream (token expired, server restart) and errors with an `HttpErrorResponse` when it refuses
   * it (status 0 when the connection fails). Unsubscribing closes the connection.
   *
   * @param levels empty for all levels
   */
  stream(projectId: string, levels: readonly Level[]): Observable<LiveTailMessage> {
    return new Observable<LiveTailMessage>((subscriber) => {
      const url =
        `/api/projects/${encodeURIComponent(projectId)}/logs/stream` +
        (levels.length ? `?level=${encodeURIComponent(levels.join(','))}` : '');
      const token = this.auth.token();
      if (!token) {
        // Expired while the page was open: same as a 401 from the server.
        endExpiredSession(this.auth, this.router);
        subscriber.error(new HttpErrorResponse({ status: 401, url }));
        return;
      }
      const controller = new AbortController();

      const read = async (): Promise<void> => {
        const response = await fetch(url, {
          headers: { Accept: 'text/event-stream', Authorization: `Bearer ${token}` },
          cache: 'no-store',
          signal: controller.signal,
        });
        if (!response.ok || !response.body) {
          if (response.status === 401) {
            endExpiredSession(this.auth, this.router);
          }
          subscriber.error(
            new HttpErrorResponse({
              status: response.status,
              statusText: response.statusText,
              error: await problem(response),
              url,
            }),
          );
          return;
        }
        subscriber.next({ type: 'open' });
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        const parser = new SseParser();
        for (;;) {
          const { value, done } = await reader.read();
          if (done) {
            break;
          }
          for (const event of parser.push(decoder.decode(value, { stream: true }))) {
            const message = toMessage(event.event, event.data);
            if (message) {
              subscriber.next(message);
            }
          }
        }
        subscriber.complete();
      };

      read().catch((error: unknown) => {
        if (!controller.signal.aborted) {
          subscriber.error(new HttpErrorResponse({ status: 0, error, url }));
        }
      });
      return () => controller.abort();
    });
  }
}

function toMessage(event: string, data: string): LiveTailMessage | null {
  try {
    if (event === 'log') {
      return { type: 'log', entry: JSON.parse(data) as LogEntry };
    }
    if (event === 'dropped') {
      const count: unknown = (JSON.parse(data) as { count?: unknown }).count;
      return typeof count === 'number' ? { type: 'dropped', count } : null;
    }
  } catch {
    // Not JSON: skip the event rather than end the stream.
  }
  return null;
}

/** The problem-details body, for `toApiError`; null when there is none. */
async function problem(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch {
    return null;
  }
}
