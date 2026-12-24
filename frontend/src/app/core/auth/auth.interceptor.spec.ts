import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { safeReturnUrl } from './auth.guards';
import { authInterceptor } from './auth.interceptor';
import { AuthService } from './auth.service';

describe('authInterceptor', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let auth: AuthService;
  let router: Router;

  beforeEach(() => {
    localStorage.setItem(
      'tracewell.session',
      JSON.stringify({ token: 'the-token', expiresAt: Date.now() + 60_000, email: 'a@b.c' }),
    );
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
    router = TestBed.inject(Router);
  });

  afterEach(() => {
    httpMock.verify();
    localStorage.clear();
  });

  it('adds the bearer token to API calls', () => {
    http.get('/api/projects').subscribe();

    const request = httpMock.expectOne('/api/projects');
    expect(request.request.headers.get('Authorization')).toBe('Bearer the-token');
    request.flush([]);
  });

  it('never sends the token to login, register or other hosts', () => {
    http.post('/api/auth/login', {}).subscribe();
    http.get('https://example.com/api/projects').subscribe();

    expect(httpMock.expectOne('/api/auth/login').request.headers.has('Authorization')).toBe(false);
    expect(
      httpMock.expectOne('https://example.com/api/projects').request.headers.has('Authorization'),
    ).toBe(false);
  });

  it('logs out and goes to the login page on 401', () => {
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    let status = 0;

    http.get('/api/projects').subscribe({ error: (e: { status: number }) => (status = e.status) });
    httpMock.expectOne('/api/projects').flush({}, { status: 401, statusText: 'Unauthorized' });

    expect(status).toBe(401);
    expect(auth.isLoggedIn()).toBe(false);
    expect(navigate).toHaveBeenCalledWith(['/login'], {
      queryParams: { returnUrl: '/', reason: 'expired' },
    });
  });

  it('keeps the session on other errors', () => {
    http.get('/api/projects/x').subscribe({ error: () => undefined });
    httpMock.expectOne('/api/projects/x').flush({}, { status: 404, statusText: 'Not Found' });

    expect(auth.isLoggedIn()).toBe(true);
  });
});

describe('safeReturnUrl', () => {
  it('keeps in-app paths', () => {
    expect(safeReturnUrl('/projects/p1/logs?level=ERROR')).toBe('/projects/p1/logs?level=ERROR');
  });

  it.each([
    null,
    undefined,
    '',
    'https://evil.example',
    '//evil.example',
    '/\\evil.example',
    '/login',
  ])('falls back to /projects for %s', (value) => {
    expect(safeReturnUrl(value)).toBe('/projects');
  });
});
