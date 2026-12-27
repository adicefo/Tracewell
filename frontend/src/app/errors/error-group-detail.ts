import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, effect, inject, input, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { describeWithFields, toApiError } from '../core/api-error';
import { DetailFilter, LogDetail } from '../logs/log-detail';
import { DEFAULT_FILTERS, LogFilters, filtersToParams } from '../logs/log-filters';
import { LogEntry } from '../logs/log.service';
import { ErrorGroup, ErrorGroupService } from './error-group.service';

type Status = 'loading' | 'loaded' | 'error';

/** Drill-down: one error group and its occurrences, newest first, with the explorer's detail panel. */
@Component({
  selector: 'app-error-group-detail',
  imports: [
    DatePipe,
    DecimalPipe,
    RouterLink,
    MatButtonModule,
    MatIconModule,
    MatProgressBarModule,
    MatTableModule,
    MatTooltipModule,
    LogDetail,
  ],
  templateUrl: './error-group-detail.html',
  styleUrl: './error-group-detail.scss',
  host: { '(document:keydown.escape)': 'selected.set(null)' },
})
export class ErrorGroupDetail {
  private readonly errorGroups = inject(ErrorGroupService);
  private readonly router = inject(Router);

  /** Bound from the route's `:projectId` and `:groupId`. */
  readonly projectId = input.required<string>();
  readonly groupId = input.required<string>();

  protected readonly columns = ['timestamp', 'level', 'service', 'message'];

  protected readonly group = signal<ErrorGroup | null>(null);
  protected readonly items = signal<LogEntry[]>([]);
  protected readonly nextCursor = signal<string | null>(null);
  protected readonly status = signal<Status>('loading');
  protected readonly error = signal<string | null>(null);
  protected readonly notFound = signal(false);
  protected readonly loadingMore = signal(false);
  protected readonly moreError = signal<string | null>(null);
  protected readonly selected = signal<LogEntry | null>(null);

  private readonly refreshes = signal(0);
  private request?: Subscription;

  constructor() {
    effect(() => {
      const projectId = this.projectId();
      const groupId = this.groupId();
      this.refreshes();
      untracked(() => this.fetch(projectId, groupId, null));
    });
  }

  protected refresh(): void {
    this.refreshes.update((n) => n + 1);
  }

  protected loadMore(): void {
    const cursor = this.nextCursor();
    if (cursor && !this.loadingMore()) {
      this.fetch(this.projectId(), this.groupId(), cursor);
    }
  }

  protected select(entry: LogEntry): void {
    this.selected.set(this.selected()?.id === entry.id ? null : entry);
  }

  /**
   * The detail panel's filter buttons open the log explorer, so an occurrence can be seen in context
   * (for example every line of the same order). All time, because an occurrence can be older than the
   * explorer's default window.
   */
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

  private fetch(projectId: string, groupId: string, cursor: string | null): void {
    const append = cursor !== null;
    if (append) {
      this.loadingMore.set(true);
      this.moreError.set(null);
    } else {
      this.status.set('loading');
      this.error.set(null);
      this.notFound.set(false);
      this.items.set([]);
      this.nextCursor.set(null);
      this.selected.set(null);
    }
    this.request?.unsubscribe();
    this.request = this.errorGroups.logs(projectId, groupId, cursor).subscribe({
      next: (page) => {
        this.group.set(page.group);
        this.items.update((items) => (append ? [...items, ...page.items] : page.items));
        this.nextCursor.set(page.nextCursor);
        this.status.set('loaded');
        this.loadingMore.set(false);
      },
      error: (err: unknown) => {
        const apiError = toApiError(err);
        if (append) {
          this.moreError.set(describeWithFields(apiError));
          this.loadingMore.set(false);
          return;
        }
        // 404: removed by retention once all its entries expired, or another project's group.
        // 400: a hand-edited URL with an id that is not a UUID.
        const missing = apiError.status === 404 || apiError.status === 400;
        this.notFound.set(missing);
        this.group.set(null);
        this.error.set(missing ? 'Error group not found.' : describeWithFields(apiError));
        this.status.set('error');
      },
    });
  }
}
