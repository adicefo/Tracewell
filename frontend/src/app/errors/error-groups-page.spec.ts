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
import { ErrorGroup } from './error-group.service';
import { ErrorGroupsPage } from './error-groups-page';

@Component({ template: 'group page' })
class GroupStub {}

function group(id: string, overrides: Partial<ErrorGroup> = {}): ErrorGroup {
  return {
    id,
    title: `NullPointerException in Shop.${id}`,
    firstSeen: '2026-12-24T09:00:00Z',
    lastSeen: '2026-12-24T10:00:00Z',
    occurrenceCount: 3,
    ...overrides,
  };
}

describe('ErrorGroupsPage', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter(
          [
            { path: 'projects/:projectId/errors', component: ErrorGroupsPage },
            { path: 'projects/:projectId/errors/:groupId', component: GroupStub },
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

  const listRequest = (): TestRequest =>
    http.expectOne((r) => r.url === '/api/projects/p1/error-groups');
  const root = (): HTMLElement => harness.routeNativeElement as HTMLElement;

  async function flush(request: TestRequest, items: ErrorGroup[], nextCursor: string | null) {
    request.flush({ items, nextCursor });
    await harness.fixture.whenStable();
  }

  it('shows each group with its title and number of occurrences', async () => {
    await harness.navigateByUrl('/projects/p1/errors');
    await flush(listRequest(), [group('a', { occurrenceCount: 1234 }), group('b')], null);

    const rows = root().querySelectorAll('tr.group-row');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('NullPointerException in Shop.a');
    expect(rows[0].textContent).toContain('1,234');
    expect(root().textContent).toContain('2 groups');
    expect(root().textContent).toContain('End of results');
  });

  it('opens the drill-down of a clicked group', async () => {
    await harness.navigateByUrl('/projects/p1/errors');
    await flush(listRequest(), [group('a')], null);

    root().querySelector<HTMLElement>('tr.group-row')!.click();
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/projects/p1/errors/a');
  });

  it('appends the next page and never shows a group twice', async () => {
    await harness.navigateByUrl('/projects/p1/errors');
    await flush(listRequest(), [group('a'), group('b')], 'cursor-2');

    [...root().querySelectorAll('button')].find((b) => b.textContent?.includes('Load more'))!.click();
    await harness.fixture.whenStable();
    const second = listRequest();
    expect(second.request.params.get('cursor')).toBe('cursor-2');
    // "b" got a new occurrence in between and comes again.
    await flush(second, [group('b'), group('c')], null);

    expect(root().querySelectorAll('tr.group-row').length).toBe(3);
  });

  it('explains what shows up here when there are no groups', async () => {
    await harness.navigateByUrl('/projects/p1/errors');
    await flush(listRequest(), [], null);

    expect(root().textContent).toContain('No errors yet');
    expect(root().textContent).toContain('ERROR and FATAL');
  });

  it('shows the error and retries', async () => {
    await harness.navigateByUrl('/projects/p1/errors');
    listRequest().flush(
      { detail: 'Database unavailable' },
      { status: 503, statusText: 'Service Unavailable' },
    );
    await harness.fixture.whenStable();
    expect(root().textContent).toContain('Database unavailable');

    [...root().querySelectorAll('button')].find((b) => b.textContent?.includes('Try again'))!.click();
    await harness.fixture.whenStable();
    await flush(listRequest(), [group('a')], null);
    expect(root().querySelectorAll('tr.group-row').length).toBe(1);
  });
});
