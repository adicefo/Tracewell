import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

export interface ApiKey {
  id: string;
  name: string;
  /** First characters of the key, enough to recognize it; the full key is never returned again. */
  prefix: string;
  createdAt: string;
  lastUsedAt: string | null;
  revokedAt: string | null;
}

/** Only the create response carries the full key. Keep it out of state that outlives the dialog. */
export interface CreatedApiKey {
  id: string;
  name: string;
  prefix: string;
  key: string;
  createdAt: string;
}

@Injectable({ providedIn: 'root' })
export class ApiKeyService {
  private readonly http = inject(HttpClient);

  list(projectId: string): Observable<ApiKey[]> {
    return this.http.get<ApiKey[]>(keysUrl(projectId));
  }

  create(projectId: string, name: string): Observable<CreatedApiKey> {
    return this.http.post<CreatedApiKey>(keysUrl(projectId), { name });
  }

  revoke(projectId: string, keyId: string): Observable<void> {
    return this.http.delete<void>(`${keysUrl(projectId)}/${encodeURIComponent(keyId)}`);
  }
}

function keysUrl(projectId: string): string {
  return `/api/projects/${encodeURIComponent(projectId)}/keys`;
}
