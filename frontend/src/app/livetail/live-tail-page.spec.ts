import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Observable, Subject } from 'rxjs';
import { Level } from '../logs/log-filters';
import { LogEntry } from '../logs/log.service';
import { LiveTailPage, MAX_ROWS, RECONNECT_DELAYS_MS } from './live-tail-page';
import { LiveTailMessage, LiveTailService } from './live-tail.service';

function entry(id: number, overrides: Partial<LogEntry> = {}): LogEntry {
  return {
    id,
    timestamp: '2026-12-30T10:00:00Z',
    receivedAt: '2026-12-30T10:00:01Z',
    level: 'INFO',
    service: 'shop',
    logger: null,
    message: `message ${id}`,
    exceptionClass: null,
    stackTrace: null,
    properties: {},
    ...overrides,
  };
}

/** Every call to `stream` opens a connection the test drives by hand. */
class FakeLiveTail {
  readonly connections: {
    projectId: string;
    levels: readonly Level[];
    events: Subject<LiveTailMessage>;
  }[] = [];
  open = 0;

  stream(projectId: string, levels: readonly Level[]): Observable<LiveTailMessage> {
    const events = new Subject<LiveTailMessage>();
    this.connections.push({ projectId, levels, events });
    return new Observable((subscriber) => {
      this.open++;
      const subscription = events.subscribe(subscriber);
      return () => {
        this.open--;
        subscription.unsubscribe();
      };
    });
  }

  get last() {
    return this.connections[this.connections.length - 1];
  }
}

describe('LiveTailPage', () => {
  let fake: FakeLiveTail;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    fake = new FakeLiveTail();
    TestBed.configureTestingModule({
      providers: [
        provideRouter(
          [
            { path: 'projects/:projectId/live', component: LiveTailPage },
            { path: 'projects/:projectId/logs', children: [] },
          ],
          withComponentInputBinding(),
        ),
        { provide: LiveTailService, useValue: fake },
      ],
    });
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => vi.useRealTimers());

  const element = () => harness.routeNativeElement as HTMLElement;
  const text = () => element().textContent ?? '';
  const rows = () => Array.from(element().querySelectorAll('tr.entry-row'));
  const button = (label: string) =>
    Array.from(element().querySelectorAll('button')).find((b) => b.textContent?.includes(label))!;

  async function send(...messages: LiveTailMessage[]) {
    messages.forEach((message) => fake.last.events.next(message));
    await harness.fixture.whenStable();
  }

  const log = (e: LogEntry): LiveTailMessage => ({ type: 'log', entry: e });

  it('connects with the levels from the URL and shows entries newest first', async () => {
    await harness.navigateByUrl('/projects/p1/live?level=error,warn');

    expect(fake.last.projectId).toBe('p1');
    expect(fake.last.levels).toEqual(['WARN', 'ERROR']);
    expect(text()).toContain('Connecting');

    await send({ type: 'open' }, log(entry(1)), log(entry(2)));

    expect(text()).toContain('Live');
    expect(rows().map((r) => r.textContent)).toEqual([
      expect.stringContaining('message 2'),
      expect.stringContaining('message 1'),
    ]);
  });

  it('waits with an empty state until the first entry arrives', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    await send({ type: 'open' });

    expect(text()).toContain('Waiting for new');
    expect(rows()).toHaveLength(0);
  });

  it('keeps only the newest entries', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    for (let id = 1; id <= MAX_ROWS + 5; id++) {
      fake.last.events.next(log(entry(id)));
    }
    await harness.fixture.whenStable();

    expect(rows()).toHaveLength(MAX_ROWS);
    expect(rows()[0].textContent).toContain(`message ${MAX_ROWS + 5}`);
    expect(rows()[MAX_ROWS - 1].textContent).toContain('message 6');
  });

  it('holds new entries back while paused and shows them on resume', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    await send({ type: 'open' }, log(entry(1)));

    button('Pause').click();
    await send(log(entry(2)), log(entry(3)));

    expect(text()).toContain('Paused');
    expect(text()).toContain('2 new entries while paused');
    expect(rows()).toHaveLength(1);
    expect(fake.open).toBe(1);

    button('Resume').click();
    await harness.fixture.whenStable();

    expect(rows().map((r) => r.textContent)).toEqual([
      expect.stringContaining('message 3'),
      expect.stringContaining('message 2'),
      expect.stringContaining('message 1'),
    ]);
    expect(text()).not.toContain('while paused');
  });

  it('adds up dropped counts and clears them with the entries', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    await send(log(entry(1)), { type: 'dropped', count: 3 }, { type: 'dropped', count: 4 });

    expect(text()).toContain('7 entries were skipped');

    button('Clear').click();
    await harness.fixture.whenStable();

    expect(text()).not.toContain('skipped');
    expect(rows()).toHaveLength(0);
  });

  it('reconnects with the new levels when a level is toggled, keeping matching entries', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    await send(log(entry(1, { level: 'INFO' })), log(entry(2, { level: 'ERROR' })));

    const errorToggle = element().querySelector<HTMLButtonElement>('.level-ERROR button')!;
    errorToggle.click();
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/projects/p1/live?level=ERROR');
    expect(fake.connections).toHaveLength(2);
    expect(fake.last.levels).toEqual(['ERROR']);
    expect(fake.open).toBe(1);
    expect(rows().map((r) => r.textContent)).toEqual([expect.stringContaining('message 2')]);
  });

  // Fake timers stop Angular's whenStable from settling, so these tests render with detectChanges.
  function sendNow(...messages: LiveTailMessage[]) {
    messages.forEach((message) => fake.last.events.next(message));
    harness.fixture.detectChanges();
  }

  it('reconnects with a growing delay when the stream ends or the connection fails', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    vi.useFakeTimers();
    sendNow({ type: 'open' }, log(entry(1)));

    fake.last.events.complete();
    harness.fixture.detectChanges();
    expect(text()).toContain('Reconnecting');
    expect(text()).toContain('not replayed');

    vi.advanceTimersByTime(RECONNECT_DELAYS_MS[0]);
    expect(fake.connections).toHaveLength(2);

    fake.last.events.error(new HttpErrorResponse({ status: 0 }));
    vi.advanceTimersByTime(RECONNECT_DELAYS_MS[0]);
    expect(fake.connections).toHaveLength(2);
    vi.advanceTimersByTime(RECONNECT_DELAYS_MS[1] - RECONNECT_DELAYS_MS[0]);
    expect(fake.connections).toHaveLength(3);

    sendNow({ type: 'open' });
    expect(text()).toContain('Live');
    // Entries from before the gap stay.
    expect(rows()).toHaveLength(1);
  });

  it('shows a refusal and does not retry on its own', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    vi.useFakeTimers();

    fake.last.events.error(
      new HttpErrorResponse({
        status: 429,
        error: {
          status: 429,
          detail: 'Too many live tail streams are open; close one and try again',
        },
      }),
    );
    harness.fixture.detectChanges();

    expect(text()).toContain('Too many live tail streams are open');
    vi.advanceTimersByTime(60_000);
    expect(fake.connections).toHaveLength(1);

    button('Try again').click();
    expect(fake.connections).toHaveLength(2);
  });

  it('closes the stream when leaving the page', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    expect(fake.open).toBe(1);

    await harness.navigateByUrl('/projects/p1/logs');

    expect(fake.open).toBe(0);
  });

  it('opens the explorer over all time from the detail panel', async () => {
    await harness.navigateByUrl('/projects/p1/live');
    await send(log(entry(1, { service: 'billing' })));

    (rows()[0] as HTMLElement).click();
    await harness.fixture.whenStable();
    element()
      .querySelector<HTMLButtonElement>('button[aria-label="Filter by this service"]')!
      .click();
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/projects/p1/logs?range=all&service=billing');
  });

  describe('corner cases', () => {
    const detail = () => element().querySelector('app-log-detail');
    const refused = (status: number) => new HttpErrorResponse({ status, error: { detail: 'no' } });

    it('counts everything that arrives while paused, holds only the newest MAX_ROWS, and caps the merge', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      await send(log(entry(1)));

      button('Pause').click();
      const paused = MAX_ROWS + 10;
      for (let id = 2; id < 2 + paused; id++) {
        fake.last.events.next(log(entry(id)));
      }
      await harness.fixture.whenStable();

      expect(text()).toContain(`${paused} new entries while paused`);
      expect(rows()).toHaveLength(1);

      button('Resume').click();
      await harness.fixture.whenStable();

      // 510 held back, 500 kept; with the one already on screen that is 501, so the oldest (id 1) falls off.
      expect(rows()).toHaveLength(MAX_ROWS);
      expect(rows()[0].textContent).toContain(`message ${paused + 1}`);
      expect(rows()[MAX_ROWS - 1].textContent).toContain(`message ${paused + 2 - MAX_ROWS}`);
      expect(text()).not.toContain('while paused');
    });

    it('filters held entries when the levels change while paused', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      await send({ type: 'open' });
      button('Pause').click();
      await send(
        log(entry(1, { level: 'INFO' })),
        log(entry(2, { level: 'ERROR' })),
        log(entry(3, { level: 'WARN' })),
      );

      await harness.navigateByUrl('/projects/p1/live?level=ERROR');
      expect(fake.connections).toHaveLength(2);
      expect(fake.last.levels).toEqual(['ERROR']);
      // Still paused: the new connection must not show anything by itself.
      expect(rows()).toHaveLength(0);

      button('Resume').click();
      await harness.fixture.whenStable();

      expect(rows().map((r) => r.textContent)).toEqual([expect.stringContaining('message 2')]);
    });

    it('deselects the selected entry when the new levels exclude it, and keeps it when they do not', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      await send(log(entry(1, { level: 'INFO' })), log(entry(2, { level: 'ERROR' })));
      (rows()[0] as HTMLElement).click(); // the ERROR entry
      await harness.fixture.whenStable();
      expect(detail()).not.toBeNull();

      await harness.navigateByUrl('/projects/p1/live?level=ERROR,INFO');
      expect(detail()).not.toBeNull();

      await harness.navigateByUrl('/projects/p1/live?level=INFO');
      expect(detail()).toBeNull();
      expect(rows()).toHaveLength(1);
    });

    it('clears entries and the dropped count when another project is opened', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      await send(log(entry(1)), { type: 'dropped', count: 4 });
      (rows()[0] as HTMLElement).click();
      await harness.fixture.whenStable();
      expect(text()).toContain('4 entries were skipped');

      await harness.navigateByUrl('/projects/p2/live');

      expect(fake.last.projectId).toBe('p2');
      expect(fake.open).toBe(1);
      expect(rows()).toHaveLength(0);
      expect(detail()).toBeNull();
      expect(text()).not.toContain('skipped');
    });

    it('still counts dropped notices while paused', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      await send({ type: 'open' });
      button('Pause').click();

      await send({ type: 'dropped', count: 5 });

      expect(text()).toContain('5 entries were skipped');
    });

    // Fake timers stop Angular's whenStable from settling, so these navigate first (see above).
    it('caps the reconnect delay at the last one and starts over after a successful open', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      vi.useFakeTimers();

      // Two more failures than there are delays: the last two must both wait the longest delay.
      for (let failure = 0; failure < RECONNECT_DELAYS_MS.length + 2; failure++) {
        const delay = RECONNECT_DELAYS_MS[Math.min(failure, RECONNECT_DELAYS_MS.length - 1)];
        const before = fake.connections.length;
        fake.last.events.error(refused(0));
        vi.advanceTimersByTime(delay - 1);
        expect(fake.connections).toHaveLength(before);
        vi.advanceTimersByTime(1);
        expect(fake.connections).toHaveLength(before + 1);
      }

      sendNow({ type: 'open' });
      const before = fake.connections.length;
      fake.last.events.complete();
      vi.advanceTimersByTime(RECONNECT_DELAYS_MS[0]);

      expect(fake.connections).toHaveLength(before + 1);
    });

    it('retries server errors but not an expired session', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      vi.useFakeTimers();

      fake.last.events.error(refused(503));
      vi.advanceTimersByTime(RECONNECT_DELAYS_MS[0]);
      expect(fake.connections).toHaveLength(2);

      fake.last.events.error(refused(401));
      harness.fixture.detectChanges();
      vi.advanceTimersByTime(60_000);

      expect(fake.connections).toHaveLength(2);
      expect(text()).toContain('Not connected');
    });

    it('cancels a pending reconnect when the page is left', async () => {
      await harness.navigateByUrl('/projects/p1/live');
      vi.useFakeTimers();
      fake.last.events.complete();
      harness.fixture.detectChanges();
      expect(text()).toContain('Reconnecting');

      harness.fixture.destroy();
      vi.advanceTimersByTime(60_000);

      expect(fake.connections).toHaveLength(1);
      expect(fake.open).toBe(0);
    });
  });
});
