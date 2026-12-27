import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, effect, inject, input, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { describeWithFields, toApiError } from '../core/api-error';
import { ErrorGroup, ErrorGroupService } from './error-group.service';

type Status = 'loading' | 'loaded' | 'error';

/** The project's error groups, most recently seen first. A click opens the group's occurrences. */
@Component({
  selector: 'app-error-groups-page',
  imports: [
    DatePipe,
    DecimalPipe,
    MatButtonModule,
    MatIconModule,
    MatProgressBarModule,
    MatTableModule,
    MatTooltipModule,
  ],
  templateUrl: './error-groups-page.html',
  styleUrl: './error-groups-page.scss',
})
export class ErrorGroupsPage {
  private readonly errorGroups = inject(ErrorGroupService);
  private readonly router = inject(Router);

  /** Bound from the parent route's `:projectId`. */
  readonly projectId = input.required<string>();

  protected readonly columns = ['title', 'occurrenceCount', 'lastSeen', 'firstSeen'];

  protected readonly items = signal<ErrorGroup[]>([]);
  protected readonly nextCursor = signal<string | null>(null);
  protected readonly status = signal<Status>('loading');
  protected readonly error = signal<string | null>(null);
  protected readonly loadingMore = signal(false);
  protected readonly moreError = signal<string | null>(null);

  private readonly refreshes = signal(0);
  private request?: Subscription;

  constructor() {
    effect(() => {
      const projectId = this.projectId();
      this.refreshes();
      untracked(() => this.fetch(projectId, null));
    });
  }

  protected refresh(): void {
    this.refreshes.update((n) => n + 1);
  }

  protected loadMore(): void {
    const cursor = this.nextCursor();
    if (cursor && !this.loadingMore()) {
      this.fetch(this.projectId(), cursor);
    }
  }

  protected open(group: ErrorGroup): void {
    void this.router.navigate(['/projects', this.projectId(), 'errors', group.id]);
  }

  protected trackById(_index: number, group: ErrorGroup): string {
    return group.id;
  }

  private fetch(projectId: string, cursor: string | null): void {
    const append = cursor !== null;
    if (append) {
      this.loadingMore.set(true);
      this.moreError.set(null);
    } else {
      this.status.set('loading');
      this.error.set(null);
      this.items.set([]);
      this.nextCursor.set(null);
    }
    this.request?.unsubscribe();
    this.request = this.errorGroups.list(projectId, cursor).subscribe({
      next: (page) => {
        // A group that got a new occurrence between pages moves up; never show it twice.
        this.items.update((items) => {
          if (!append) return page.items;
          const shown = new Set(items.map((g) => g.id));
          return [...items, ...page.items.filter((g) => !shown.has(g.id))];
        });
        this.nextCursor.set(page.nextCursor);
        this.status.set('loaded');
        this.loadingMore.set(false);
      },
      error: (err: unknown) => {
        const message = describeWithFields(toApiError(err));
        if (append) {
          this.moreError.set(message);
          this.loadingMore.set(false);
        } else {
          this.error.set(message);
          this.status.set('error');
        }
      },
    });
  }
}
