import { DatePipe } from '@angular/common';
import { Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Subscription, map } from 'rxjs';
import { describeWithFields, toApiError } from '../core/api-error';
import { DetailFilter, LogDetail } from './log-detail';
import {
  DEFAULT_FILTERS,
  LEVELS,
  Level,
  LogFilters,
  LogQuery,
  TIME_RANGES,
  TimeRange,
  filtersFromParams,
  filtersToParams,
  fromFormValue,
  hasNarrowingFilters,
  toFormValue,
  toLogQuery,
  validateFilters,
} from './log-filters';
import { LogEntry, LogService } from './log.service';

type Status = 'loading' | 'loaded' | 'error';

@Component({
  selector: 'app-log-explorer',
  imports: [
    DatePipe,
    ReactiveFormsModule,
    RouterLink,
    MatButtonModule,
    MatButtonToggleModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressBarModule,
    MatSelectModule,
    MatTableModule,
    MatTooltipModule,
    LogDetail,
  ],
  templateUrl: './log-explorer.html',
  styleUrl: './log-explorer.scss',
  host: { '(document:keydown.escape)': 'selected.set(null)' },
})
export class LogExplorer {
  private readonly logs = inject(LogService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly fb = inject(NonNullableFormBuilder);

  /** Bound from the parent route's `:projectId`. */
  readonly projectId = input.required<string>();

  protected readonly levels = LEVELS;
  protected readonly timeRanges = TIME_RANGES;
  protected readonly columns = ['timestamp', 'level', 'service', 'message'];

  /** The URL is the source of truth; the form is a draft of the next URL. */
  protected readonly filters = toSignal(this.route.queryParams.pipe(map(filtersFromParams)), {
    initialValue: DEFAULT_FILTERS,
  });
  protected readonly narrowed = computed(() => hasNarrowingFilters(this.filters()));

  protected readonly form = this.fb.group({
    range: this.fb.control<TimeRange>(DEFAULT_FILTERS.range),
    from: [''],
    to: [''],
    levels: this.fb.control<Level[]>([]),
    service: [''],
    q: [''],
    prop: [''],
  });
  protected readonly isCustomRange = toSignal(
    this.form.controls.range.valueChanges.pipe(map((range) => range === 'custom')),
    { initialValue: false },
  );

  protected readonly items = signal<LogEntry[]>([]);
  protected readonly nextCursor = signal<string | null>(null);
  protected readonly status = signal<Status>('loading');
  protected readonly error = signal<string | null>(null);
  protected readonly loadingMore = signal(false);
  protected readonly moreError = signal<string | null>(null);
  protected readonly selected = signal<LogEntry | null>(null);
  /** The resolved window of the current search, shown above the table. */
  protected readonly query = signal<LogQuery | null>(null);

  private readonly refreshes = signal(0);
  private request?: Subscription;

  constructor() {
    // Runs on every URL filter change, project change and refresh click.
    effect(() => {
      const projectId = this.projectId();
      const filters = this.filters();
      this.refreshes();
      untracked(() => this.search(projectId, filters));
    });
  }

  /** Writes the form to the URL, which triggers the search. Same URL = refresh the relative range. */
  protected apply(): void {
    const filters = fromFormValue(this.form.getRawValue());
    if (!this.showValidation(filters)) {
      return;
    }
    const tree = this.router.createUrlTree([], {
      relativeTo: this.route,
      queryParams: filtersToParams(filters),
    });
    if (this.router.serializeUrl(tree) === this.router.url) {
      this.refresh();
    } else {
      void this.router.navigateByUrl(tree);
    }
  }

  /** Re-runs the current search; "last 15 minutes" moves forward to now. */
  protected refresh(): void {
    this.refreshes.update((n) => n + 1);
  }

  protected clearFilters(): void {
    // Clears what narrows the results but keeps the time window the user is looking at.
    const { range, from, to } = this.filters();
    this.form.reset(toFormValue({ ...DEFAULT_FILTERS, range, from, to }));
    this.apply();
  }

  protected onRangeChange(range: TimeRange): void {
    // Presets apply at once; a custom range waits until both dates are entered and submitted.
    if (range !== 'custom') {
      this.apply();
    }
  }

  protected applyDetailFilter(filter: DetailFilter): void {
    this.form.controls[filter.field].setValue(filter.value);
    this.apply();
  }

  protected loadMore(): void {
    const query = this.query();
    const cursor = this.nextCursor();
    if (!query || !cursor || this.loadingMore()) {
      return;
    }
    this.fetch(this.projectId(), query, cursor);
  }

  protected select(entry: LogEntry): void {
    this.selected.set(this.selected()?.id === entry.id ? null : entry);
  }

  protected rangeLabel(): string {
    const filters = this.filters();
    return TIME_RANGES.find((r) => r.key === filters.range)?.label ?? '';
  }

  protected trackById(_index: number, entry: LogEntry): number {
    return entry.id;
  }

  private search(projectId: string, filters: LogFilters): void {
    this.form.reset(toFormValue(filters));
    this.request?.unsubscribe();
    this.items.set([]);
    this.nextCursor.set(null);
    this.selected.set(null);
    this.moreError.set(null);
    this.loadingMore.set(false);
    if (!this.showValidation(filters)) {
      // Only reachable with a hand-edited URL; the form blocks invalid input before it gets there.
      this.query.set(null);
      this.status.set('error');
      this.error.set('Some filters are invalid. Fix them and search again.');
      return;
    }
    const query = toLogQuery(filters, new Date());
    this.query.set(query);
    this.fetch(projectId, query, null);
  }

  private fetch(projectId: string, query: LogQuery, cursor: string | null): void {
    const append = cursor !== null;
    if (append) {
      this.loadingMore.set(true);
      this.moreError.set(null);
    } else {
      this.status.set('loading');
      this.error.set(null);
    }
    this.request?.unsubscribe();
    this.request = this.logs.find(projectId, query, cursor).subscribe({
      next: (page) => {
        this.items.update((items) => (append ? [...items, ...page.items] : page.items));
        this.nextCursor.set(page.nextCursor);
        this.status.set('loaded');
        this.loadingMore.set(false);
      },
      error: (err: unknown) => {
        const message = describeWithFields(toApiError(err));
        if (append) {
          // Keep what is already loaded; the button lets the user retry.
          this.moreError.set(message);
          this.loadingMore.set(false);
        } else {
          this.error.set(message);
          this.status.set('error');
        }
      },
    });
  }

  /** Puts client-side validation messages on the form fields; true when there are none. */
  private showValidation(filters: LogFilters): boolean {
    const errors = validateFilters(filters);
    for (const name of ['prop', 'to'] as const) {
      const control = this.form.controls[name];
      const message = errors[name];
      control.setErrors(message ? { invalid: message } : null);
      if (message) {
        control.markAsTouched();
      }
    }
    return Object.keys(errors).length === 0;
  }
}
