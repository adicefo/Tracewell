import { DatePipe, DecimalPipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleChange, MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatIconModule } from '@angular/material/icon';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { describeWithFields, toApiError } from '../core/api-error';
import { DetailFilter, LogDetail } from '../logs/log-detail';
import {
  DEFAULT_FILTERS,
  LEVELS,
  Level,
  LogFilters,
  filtersToParams,
  parseLevels,
} from '../logs/log-filters';
import { LogEntry } from '../logs/log.service';
import { LiveTailMessage, LiveTailService } from './live-tail.service';

/** Rows kept on screen (and while paused); older ones fall off the bottom. The explorer has them all. */
export const MAX_ROWS = 500;

/** Waits before reconnecting: quick at first, then backing off so a down server isn't hammered. */
export const RECONNECT_DELAYS_MS = [1000, 2000, 5000, 10_000, 30_000];

type Connection = 'connecting' | 'live' | 'reconnecting' | 'error';

/**
 * New entries of a project as they are written, newest first. Levels are a server-side filter kept in
 * the URL (`?level=ERROR,FATAL`), like the explorer's. Pausing keeps the connection open and holds new
 * entries back until Resume.
 */
@Component({
  selector: 'app-live-tail-page',
  imports: [
    DatePipe,
    DecimalPipe,
    MatButtonModule,
    MatButtonToggleModule,
    MatIconModule,
    MatTableModule,
    MatTooltipModule,
    LogDetail,
  ],
  templateUrl: './live-tail-page.html',
  styleUrl: './live-tail-page.scss',
  host: { '(document:keydown.escape)': 'selected.set(null)' },
})
export class LiveTailPage {
  private readonly liveTail = inject(LiveTailService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  /** Bound from the parent route's `:projectId` and the `level` query parameter. */
  readonly projectId = input.required<string>();
  readonly level = input<string>();

  protected readonly allLevels = LEVELS;
  protected readonly maxRows = MAX_ROWS;
  protected readonly columns = ['timestamp', 'level', 'service', 'message'];

  // A string, so the stream only reconnects when the set of levels really changes.
  private readonly levelKey = computed(() => parseLevels(this.level()).join(','));
  protected readonly levels = computed(() => parseLevels(this.levelKey()));

  protected readonly entries = signal<LogEntry[]>([]);
  /** Entries held back while paused, newest first (at most MAX_ROWS). */
  private readonly held = signal<LogEntry[]>([]);
  /** Everything that arrived while paused, including what no longer fits into `held`. */
  protected readonly newWhilePaused = signal(0);
  protected readonly paused = signal(false);
  protected readonly dropped = signal(0);
  protected readonly connection = signal<Connection>('connecting');
  protected readonly error = signal<string | null>(null);
  protected readonly selected = signal<LogEntry | null>(null);

  private connectedTo: string | null = null;
  private subscription?: Subscription;
  private retryTimer?: ReturnType<typeof setTimeout>;
  private failures = 0;

  constructor() {
    effect(() => {
      const projectId = this.projectId();
      const levels = this.levels();
      untracked(() => this.restart(projectId, levels));
    });
    inject(DestroyRef).onDestroy(() => this.disconnect());
  }

  protected setLevels(change: MatButtonToggleChange): void {
    const levels = parseLevels((change.value as string[]).join(','));
    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams: { level: levels.length ? levels.join(',') : null },
      queryParamsHandling: 'merge',
    });
  }

  protected togglePause(): void {
    if (this.paused()) {
      const held = this.held();
      this.entries.update((entries) => [...held, ...entries].slice(0, MAX_ROWS));
      this.held.set([]);
      this.newWhilePaused.set(0);
    }
    this.paused.update((paused) => !paused);
  }

  protected clear(): void {
    this.entries.set([]);
    this.held.set([]);
    this.newWhilePaused.set(0);
    this.dropped.set(0);
    this.selected.set(null);
  }

  /** After an error that is not retried on its own (for example too many open streams). */
  protected retry(): void {
    this.failures = 0;
    this.connect(this.projectId(), this.levels());
  }

  protected select(entry: LogEntry): void {
    this.selected.set(this.selected()?.id === entry.id ? null : entry);
  }

  /** Same as the error drill-down: the explorer shows the entry in context, over all time. */
  protected openInExplorer(filter: DetailFilter): void {
    const filters: LogFilters = { ...DEFAULT_FILTERS, range: 'all' };
    filters[filter.field] = filter.value;
    void this.router.navigate(['/projects', this.projectId(), 'logs'], {
      queryParams: filtersToParams(filters),
    });
  }

  protected trackById(_index: number, entry: LogEntry): number {
    return entry.id;
  }

  /** New project or levels: what is on screen and does not match goes, the rest stays. */
  private restart(projectId: string, levels: Level[]): void {
    const matches = (entry: LogEntry) => levels.length === 0 || levels.includes(entry.level);
    if (this.connectedTo !== null && this.connectedTo !== projectId) {
      this.clear();
    } else {
      this.entries.update((entries) => entries.filter(matches));
      this.held.update((held) => held.filter(matches));
      const selected = this.selected();
      if (selected && !matches(selected)) {
        this.selected.set(null);
      }
    }
    this.failures = 0;
    this.connect(projectId, levels);
  }

  private connect(projectId: string, levels: Level[]): void {
    this.disconnect();
    this.connectedTo = projectId;
    this.error.set(null);
    this.connection.set(this.failures > 0 ? 'reconnecting' : 'connecting');
    this.subscription = this.liveTail.stream(projectId, levels).subscribe({
      next: (message) => this.receive(message),
      error: (error: unknown) => this.disconnected(error),
      complete: () => this.disconnected(null),
    });
  }

  private disconnect(): void {
    clearTimeout(this.retryTimer);
    this.subscription?.unsubscribe();
    this.subscription = undefined;
  }

  private receive(message: LiveTailMessage): void {
    switch (message.type) {
      case 'open':
        this.failures = 0;
        this.connection.set('live');
        break;
      case 'log':
        if (this.paused()) {
          this.held.update((held) => [message.entry, ...held].slice(0, MAX_ROWS));
          this.newWhilePaused.update((n) => n + 1);
        } else {
          this.entries.update((entries) => [message.entry, ...entries].slice(0, MAX_ROWS));
        }
        break;
      case 'dropped':
        this.dropped.update((n) => n + message.count);
        break;
    }
  }

  /**
   * The stream ended (`error` null: the server closed it, e.g. at token expiry or a restart) or failed.
   * Connection problems and server errors are retried with a growing delay; refusals are not.
   */
  private disconnected(error: unknown): void {
    this.subscription = undefined;
    const status = error instanceof HttpErrorResponse ? error.status : 0;
    if (status === 401) {
      // The service has already ended the session and is on its way to the login page.
      this.connection.set('error');
      return;
    }
    if (status >= 400 && status < 500) {
      this.connection.set('error');
      this.error.set(describeWithFields(toApiError(error)));
      return;
    }
    const delay = RECONNECT_DELAYS_MS[Math.min(this.failures, RECONNECT_DELAYS_MS.length - 1)];
    this.failures++;
    this.connection.set('reconnecting');
    this.retryTimer = setTimeout(() => this.connect(this.projectId(), this.levels()), delay);
  }
}
