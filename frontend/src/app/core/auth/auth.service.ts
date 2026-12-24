import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Observable, map, switchMap } from 'rxjs';

interface TokenResponse {
  accessToken: string;
  tokenType: string;
  expiresAt: string;
}

interface Session {
  token: string;
  /** Epoch milliseconds. */
  expiresAt: number;
  email: string;
}

const STORAGE_KEY = 'tracewell.session';

/**
 * Holds the login session. The JWT is short-lived (1h by default) and there are no refresh tokens,
 * so an expired session simply ends and the user logs in again.
 *
 * The token lives in localStorage so it survives reloads and new tabs. That makes it readable by any
 * script on the page, which is why the UI never renders log content as HTML (see CLAUDE.md).
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly session = signal<Session | null>(restore());

  readonly isLoggedIn = computed(() => this.session() !== null);
  readonly email = computed(() => this.session()?.email ?? null);

  login(email: string, password: string): Observable<void> {
    return this.http.post<TokenResponse>('/api/auth/login', { email, password }).pipe(
      map((response) => {
        const session: Session = {
          token: response.accessToken,
          expiresAt: Date.parse(response.expiresAt),
          email: emailClaim(response.accessToken) ?? email.trim().toLowerCase(),
        };
        localStorage.setItem(STORAGE_KEY, JSON.stringify(session));
        this.session.set(session);
      }),
    );
  }

  /** Registers and then logs in, so a new user lands in the app without typing the password twice. */
  register(email: string, password: string): Observable<void> {
    return this.http
      .post('/api/auth/register', { email, password })
      .pipe(switchMap(() => this.login(email, password)));
  }

  logout(): void {
    localStorage.removeItem(STORAGE_KEY);
    this.session.set(null);
  }

  /** The token to send, or null when there is none or it has expired (which also ends the session). */
  token(): string | null {
    const session = this.session();
    if (!session) {
      return null;
    }
    if (session.expiresAt <= Date.now()) {
      this.logout();
      return null;
    }
    return session.token;
  }
}

function restore(): Session | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      return null;
    }
    const parsed: unknown = JSON.parse(raw);
    if (
      typeof parsed === 'object' &&
      parsed !== null &&
      'token' in parsed &&
      'expiresAt' in parsed &&
      'email' in parsed &&
      typeof parsed.token === 'string' &&
      typeof parsed.expiresAt === 'number' &&
      typeof parsed.email === 'string' &&
      parsed.expiresAt > Date.now()
    ) {
      return { token: parsed.token, expiresAt: parsed.expiresAt, email: parsed.email };
    }
  } catch {
    // Corrupt or foreign value: treat as logged out.
  }
  localStorage.removeItem(STORAGE_KEY);
  return null;
}

/** The backend puts the normalized email in the token; reading it needs no signature check. */
function emailClaim(token: string): string | null {
  try {
    const payload = token.split('.')[1];
    const json = atob(payload.replace(/-/g, '+').replace(/_/g, '/'));
    const claims: unknown = JSON.parse(json);
    if (typeof claims === 'object' && claims !== null && 'email' in claims) {
      return typeof claims.email === 'string' ? claims.email : null;
    }
  } catch {
    // Not a JWT we can read; fall back to what the user typed.
  }
  return null;
}
