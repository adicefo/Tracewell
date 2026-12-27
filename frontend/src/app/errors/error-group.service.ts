import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { LogEntry, PAGE_SIZE } from '../logs/log.service';

export interface ErrorGroup {
  id: string;
  /** For example "NullPointerException in DiscountService.apply", or a normalized message. */
  title: string;
  /** Event times of the oldest and newest occurrence. */
  firstSeen: string;
  lastSeen: string;
  /** Every occurrence since the group appeared, also those already deleted by retention. */
  occurrenceCount: number;
}

export interface ErrorGroupPage {
  items: ErrorGroup[];
  nextCursor: string | null;
}

/** One page of a group's entries, newest first, with the group's current numbers. */
export interface ErrorGroupLogs {
  group: ErrorGroup;
  items: LogEntry[];
  nextCursor: string | null;
}

@Injectable({ providedIn: 'root' })
export class ErrorGroupService {
  private readonly http = inject(HttpClient);

  /** Most recently seen first. */
  list(projectId: string, cursor?: string | null): Observable<ErrorGroupPage> {
    return this.http.get<ErrorGroupPage>(`/api/projects/${encodeURIComponent(projectId)}/error-groups`, {
      params: pageParams(cursor),
    });
  }

  logs(projectId: string, groupId: string, cursor?: string | null): Observable<ErrorGroupLogs> {
    return this.http.get<ErrorGroupLogs>(
      `/api/projects/${encodeURIComponent(projectId)}/error-groups/${encodeURIComponent(groupId)}/logs`,
      { params: pageParams(cursor) },
    );
  }
}

// Cursors are base64url (letters, digits, - and _), so the default parameter encoding is safe here.
function pageParams(cursor?: string | null): HttpParams {
  let params = new HttpParams().set('limit', PAGE_SIZE);
  if (cursor) params = params.set('cursor', cursor);
  return params;
}
