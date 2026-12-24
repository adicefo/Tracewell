import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { LogExplorer } from './log-explorer';
import { LogEntry } from './log.service';

function entry(id: number, overrides: Partial<LogEntry> = {}): LogEntry {
  return {
    id,
    timestamp: `2026-12-24T10:00:${String(id % 60).padStart(2, '0')}Z`,
    receivedAt: '2026-12-24T10:01:00Z',
    level: 'INFO',
    service: 'shop',
    logger: 'com.example.Shop',
    message: `message ${id}`,
    exceptionClass: null,
    stackTrace: null,
    properties: {},
    ...overrides,
  };
}

describe('LogExplorer', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(
          [{ path: 'projects/:projectId/logs', component: LogExplorer }],
          withComponentInputBinding(),
        ),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => http.verify());

  const logsRequest = (): TestRequest => http.expectOne((r) => r.url === '/api/projects/p1/logs');

  const text = (): string => (harness.routeNativeElement as HTMLElement).textContent ?? '';

  async function flush(request: TestRequest, items: LogEntry[], nextCursor: string | null) {
    request.flush({ items, nextCursor });
    await harness.fixture.whenStable();
  }

  it('searches with the filters from the URL and shows the results', async () => {
    await harness.navigateByUrl(
      '/projects/p1/logs?range=all&level=ERROR&q=timeout&prop=region%3Deu',
    );

    const request = logsRequest();
    expect(request.request.params.get('level')).toBe('ERROR');
    expect(request.request.params.get('q')).toBe('timeout');
    expect(request.request.params.get('prop')).toBe('region=eu');
    expect(request.request.params.has('from')).toBe(false);
    await flush(request, [entry(1, { level: 'ERROR', message: 'Payment timeout' })], null);

    expect(text()).toContain('Payment timeout');
    expect(text()).toContain('End of results');
  });

  it('sends a from bound for the default "last 24 hours" range', async () => {
    const before = Date.now();
    await harness.navigateByUrl('/projects/p1/logs');

    const from = Date.parse(logsRequest().request.params.get('from')!);
    expect(before - from).toBeGreaterThanOrEqual(24 * 3_600_000 - 1000);
    expect(before - from).toBeLessThan(24 * 3_600_000 + 5000);
  });

  it('appends the next page with the same time window and the cursor', async () => {
    await harness.navigateByUrl('/projects/p1/logs?range=1h');
    const first = logsRequest();
    const from = first.request.params.get('from');
    await flush(first, [entry(1), entry(2)], 'cursor-2');

    const button = [...(harness.routeNativeElement as HTMLElement).querySelectorAll('button')].find(
      (b) => b.textContent?.includes('Load more'),
    )!;
    button.click();
    await harness.fixture.whenStable();

    const second = logsRequest();
    expect(second.request.params.get('cursor')).toBe('cursor-2');
    expect(second.request.params.get('from')).toBe(from);
    await flush(second, [entry(3)], null);

    const rows = (harness.routeNativeElement as HTMLElement).querySelectorAll('tr.entry-row');
    expect(rows.length).toBe(3);
    expect(text()).toContain('message 3');
  });

  it('shows the error from the backend', async () => {
    await harness.navigateByUrl('/projects/p1/logs?range=all');

    logsRequest().flush(
      { detail: 'Request validation failed', errors: { q: 'must be at most 500 characters' } },
      { status: 400, statusText: 'Bad Request' },
    );
    await harness.fixture.whenStable();

    expect(text()).toContain('Request validation failed (q: must be at most 500 characters)');
  });

  it('distinguishes "no logs at all" from "no logs match"', async () => {
    await harness.navigateByUrl('/projects/p1/logs?range=all');
    await flush(logsRequest(), [], null);
    expect(text()).toContain('No logs in all time');
    expect(text()).toContain('API key');

    await harness.navigateByUrl('/projects/p1/logs?range=all&level=FATAL');
    await flush(logsRequest(), [], null);
    expect(text()).toContain('No logs match these filters');
  });

  it('does not call the backend for an invalid property filter in the URL', async () => {
    await harness.navigateByUrl('/projects/p1/logs?prop=novalue');

    http.expectNone((r) => r.url === '/api/projects/p1/logs');
    expect(text()).toContain('Some filters are invalid');
  });

  it('shows the details of a clicked entry, with markup as plain text', async () => {
    await harness.navigateByUrl('/projects/p1/logs?range=all');
    await flush(
      logsRequest(),
      [
        entry(1, {
          message: '<img src=x onerror=alert(1)>',
          exceptionClass: 'java.lang.IllegalStateException',
          stackTrace: 'java.lang.IllegalStateException: boom\n\tat Shop.pay(Shop.java:1)',
          properties: { orderId: '42' },
        }),
      ],
      null,
    );

    const root = harness.routeNativeElement as HTMLElement;
    root.querySelector<HTMLElement>('tr.entry-row')!.click();
    await harness.fixture.whenStable();

    const detail = root.querySelector('app-log-detail')!;
    expect(detail.textContent).toContain('IllegalStateException: boom');
    expect(detail.textContent).toContain('orderId');
    expect(detail.textContent).toContain('<img src=x onerror=alert(1)>');
    expect(root.querySelector('img')).toBeNull();
  });

  it('writes submitted filters to the URL', async () => {
    await harness.navigateByUrl('/projects/p1/logs');
    await flush(logsRequest(), [], null);

    const root = harness.routeNativeElement as HTMLElement;
    const search = root.querySelector<HTMLInputElement>('input[formcontrolname="q"]')!;
    search.value = 'payment failed';
    search.dispatchEvent(new Event('input'));
    root.querySelector('form')!.dispatchEvent(new Event('submit'));
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/projects/p1/logs?q=payment%20failed');
    expect(logsRequest().request.params.get('q')).toBe('payment failed');
  });
});
