import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuthService } from './auth.service';

/** An unsigned JWT; the UI only reads the payload. */
function fakeJwt(claims: Record<string, unknown>): string {
  const encode = (value: object) =>
    btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  return `${encode({ alg: 'HS256' })}.${encode(claims)}.signature`;
}

const inOneHour = () => new Date(Date.now() + 3_600_000).toISOString();

describe('AuthService', () => {
  let http: HttpTestingController;

  function create(): AuthService {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    return TestBed.inject(AuthService);
  }

  beforeEach(() => localStorage.clear());
  afterEach(() => http.verify());

  it('logs in, stores the session and reads the email from the token', () => {
    const auth = create();
    let done = false;

    auth.login(' Alice@Example.com ', 'secret-password').subscribe(() => (done = true));
    const request = http.expectOne('/api/auth/login');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      email: ' Alice@Example.com ',
      password: 'secret-password',
    });
    const token = fakeJwt({ sub: 'u1', email: 'alice@example.com' });
    request.flush({ accessToken: token, tokenType: 'Bearer', expiresAt: inOneHour() });

    expect(done).toBe(true);
    expect(auth.isLoggedIn()).toBe(true);
    expect(auth.email()).toBe('alice@example.com');
    expect(auth.token()).toBe(token);
    expect(localStorage.getItem('tracewell.session')).toContain(token);
  });

  it('restores a stored session on start', () => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 'stored', expiresAt: Date.now() + 60_000, email: 'a@b.c' }),
    );

    const auth = create();

    expect(auth.isLoggedIn()).toBe(true);
    expect(auth.token()).toBe('stored');
  });

  it('ignores an expired or corrupt stored session', () => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 'old', expiresAt: Date.now() - 1, email: 'a@b.c' }),
    );
    expect(create().isLoggedIn()).toBe(false);
    expect(localStorage.getItem('tracewell.session')).toBeNull();

    TestBed.resetTestingModule();
    localStorage.setItem('tracewell.session', '{not json');
    expect(create().isLoggedIn()).toBe(false);
  });

  it('ends the session once the token has expired', () => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 't', expiresAt: Date.now() + 60_000, email: 'a@b.c' }),
    );
    const auth = create();
    vi.useFakeTimers({ now: Date.now() + 120_000 });
    try {
      expect(auth.token()).toBeNull();
      expect(auth.isLoggedIn()).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it('logs out', () => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 't', expiresAt: Date.now() + 60_000, email: 'a@b.c' }),
    );
    const auth = create();

    auth.logout();

    expect(auth.isLoggedIn()).toBe(false);
    expect(localStorage.getItem('tracewell.session')).toBeNull();
  });

  it('registers and then logs in with the same credentials', () => {
    const auth = create();
    let done = false;

    auth.register('new@example.com', 'long-enough').subscribe(() => (done = true));
    http.expectOne('/api/auth/register').flush({ id: 'u1', email: 'new@example.com' });
    const login = http.expectOne('/api/auth/login');
    expect(login.request.body).toEqual({ email: 'new@example.com', password: 'long-enough' });
    login.flush({ accessToken: fakeJwt({ email: 'new@example.com' }), expiresAt: inOneHour() });

    expect(done).toBe(true);
    expect(auth.email()).toBe('new@example.com');
  });

  it('stays logged out when login fails', () => {
    const auth = create();
    let failed = false;

    auth.login('a@b.c', 'wrong').subscribe({ error: () => (failed = true) });
    http
      .expectOne('/api/auth/login')
      .flush({ detail: 'Invalid email or password' }, { status: 401, statusText: 'Unauthorized' });

    expect(failed).toBe(true);
    expect(auth.isLoggedIn()).toBe(false);
  });
});
