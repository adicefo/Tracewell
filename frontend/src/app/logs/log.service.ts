import { HttpClient, HttpParameterCodec, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { Level, LogQuery } from './log-filters';

export interface LogEntry {
  id: number;
  timestamp: string;
  receivedAt: string;
  level: Level;
  service: string | null;
  logger: string | null;
  message: string;
  exceptionClass: string | null;
  stackTrace: string | null;
  properties: Record<string, string>;
}

export interface LogPage {
  items: LogEntry[];
  /** Pass back as `cursor` for the next (older) page; null on the last page. */
  nextCursor: string | null;
}

export const PAGE_SIZE = 50;

/**
 * Angular's default encoder leaves `+` as is, which the backend decodes as a space: a search for
 * `c++` or a property value like `+01:00` would silently change. Encode everything instead.
 */
const strictEncoder: HttpParameterCodec = {
  encodeKey: (key) => encodeURIComponent(key),
  encodeValue: (value) => encodeURIComponent(value),
  decodeKey: (key) => decodeURIComponent(key),
  decodeValue: (value) => decodeURIComponent(value),
};

@Injectable({ providedIn: 'root' })
export class LogService {
  private readonly http = inject(HttpClient);

  find(projectId: string, query: LogQuery, cursor?: string | null): Observable<LogPage> {
    let params = new HttpParams({ encoder: strictEncoder }).set('limit', PAGE_SIZE);
    if (query.from) params = params.set('from', query.from);
    if (query.to) params = params.set('to', query.to);
    if (query.levels.length) params = params.set('level', query.levels.join(','));
    if (query.service) params = params.set('service', query.service);
    if (query.q) params = params.set('q', query.q);
    if (query.prop) params = params.set('prop', query.prop);
    if (cursor) params = params.set('cursor', cursor);
    return this.http.get<LogPage>(`/api/projects/${encodeURIComponent(projectId)}/logs`, {
      params,
    });
  }
}
