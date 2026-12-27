import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { LogEntry } from '../logs/log.service';
import { ErrorGroupDetail } from './error-group-detail';
import { ErrorGroup } from './error-group.service';

@Component({ template: 'other page' })
class Stub {}

const GROUP: ErrorGroup = {
  id: 'g1',
  title: 'NullPointerException in DiscountService.apply',
  firstSeen: '2026-12-24T09:00:00Z',
  lastSeen: '2026-12-24T10:00:00Z',
  occurrenceCount: 2,
};

function entry(id: number, overrides: Partial<LogEntry> = {}): LogEntry {
  return {
    id,
    timestamp: `2026-12-24T10:00:0${id}Z`,
    receivedAt: '2026-12-24T10:01:00Z',
    level: 'ERROR',
    service: 'shop',
    logger: 'com.example.Shop',
    message: `Discount failed ${id}`,
    exceptionClass: 'java.lang.NullPointerException',
    stackTrace: 'java.lang.NullPointerException\n\tat com.example.DiscountService.apply',
    properties: { orderId: `ord-${id}` },
    ...overrides,
  };
}

describe('ErrorGroupDetail', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(
          [
            { path: 'projects/:projectId/errors/:groupId', component: ErrorGroupDetail },
            { path: 'projects/:projectId/errors', component: Stub },
            { path: 'projects/:projectId/logs', component: Stub },
          ],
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

  const logsRequest = (): TestRequest =>
    http.expectOne((r) => r.url === '/api/projects/p1/error-groups/g1/logs');
  const root = (): HTMLElement => harness.routeNativeElement as HTMLElement;

  async function open(items: LogEntry[], nextCursor: string | null = null) {
    await harness.navigateByUrl('/projects/p1/errors/g1');
    logsRequest().flush({ group: GROUP, items, nextCursor });
    await harness.fixture.whenStable();
  }

  it('shows the group and its occurrences', async () => {
    await open([entry(2), entry(1)]);

    expect(root().querySelector('h2')!.textContent).toContain(
      'NullPointerException in DiscountService.apply',
    );
    expect(root().textContent).toContain('2 occurrences');
    const rows = root().querySelectorAll('tr.entry-row');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Discount failed 2');
  });

  it('loads older occurrences with the cursor', async () => {
    await open([entry(2)], 'cursor-2');

    [...root().querySelectorAll('button')].find((b) => b.textContent?.includes('Load more'))!.click();
    await harness.fixture.whenStable();
    const second = logsRequest();
    expect(second.request.params.get('cursor')).toBe('cursor-2');
    second.flush({ group: GROUP, items: [entry(1)], nextCursor: null });
    await harness.fixture.whenStable();

    expect(root().querySelectorAll('tr.entry-row').length).toBe(2);
  });

  it('shows the stack trace of a clicked occurrence', async () => {
    await open([entry(1)]);

    root().querySelector<HTMLElement>('tr.entry-row')!.click();
    await harness.fixture.whenStable();

    expect(root().querySelector('app-log-detail')!.textContent).toContain(
      'at com.example.DiscountService.apply',
    );
  });

  it('opens the log explorer for a property of an occurrence, over all time', async () => {
    await open([entry(1)]);
    root().querySelector<HTMLElement>('tr.entry-row')!.click();
    await harness.fixture.whenStable();

    root().querySelector<HTMLButtonElement>('button[aria-label="Filter by orderId"]')!.click();
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/projects/p1/logs?range=all&prop=orderId%3Dord-1');
  });

  it('says so when the group does not exist (anymore)', async () => {
    await harness.navigateByUrl('/projects/p1/errors/g1');
    logsRequest().flush(
      { detail: 'Error group not found' },
      { status: 404, statusText: 'Not Found' },
    );
    await harness.fixture.whenStable();

    expect(root().textContent).toContain('Error group not found.');
    expect(root().textContent).toContain('Back to errors');
  });
});
