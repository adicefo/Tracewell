import { DatePipe } from '@angular/common';
import { Component, effect, inject, input, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTableModule } from '@angular/material/table';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Subscription, filter, switchMap } from 'rxjs';
import { toApiError } from '../core/api-error';
import { confirmAction } from '../core/confirm-dialog';
import { ApiKey, ApiKeyService, CreatedApiKey } from './api-key.service';
import { KeyCreatedDialog } from './key-created-dialog';

@Component({
  selector: 'app-api-keys-page',
  imports: [
    DatePipe,
    ReactiveFormsModule,
    MatButtonModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressBarModule,
    MatTableModule,
    MatTooltipModule,
  ],
  templateUrl: './api-keys-page.html',
  styleUrl: './api-keys-page.scss',
})
export class ApiKeysPage {
  private readonly keys = inject(ApiKeyService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  /** Bound from the parent route's `:projectId`. */
  readonly projectId = input.required<string>();

  protected readonly columns = ['name', 'prefix', 'createdAt', 'lastUsedAt', 'status', 'actions'];
  protected readonly items = signal<ApiKey[]>([]);
  protected readonly loading = signal(true);
  protected readonly loadError = signal<string | null>(null);
  protected readonly creating = signal(false);
  private loadRequest?: Subscription;

  protected readonly form = inject(NonNullableFormBuilder).group({
    name: ['', [Validators.required, Validators.maxLength(100)]],
  });

  constructor() {
    effect(() => this.load(this.projectId()));
  }

  protected load(projectId = this.projectId()): void {
    this.loading.set(true);
    this.loadError.set(null);
    // The router reuses this component when switching projects; a late answer for the old one must not win.
    this.loadRequest?.unsubscribe();
    this.loadRequest = this.keys.list(projectId).subscribe({
      next: (keys) => {
        this.items.set(keys);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.loadError.set(toApiError(err).message);
        this.loading.set(false);
      },
    });
  }

  protected create(): void {
    const name = this.form.controls.name.value.trim();
    if (!name) {
      this.form.controls.name.setErrors({ required: true });
    }
    if (this.form.invalid || this.creating()) {
      this.form.markAllAsTouched();
      return;
    }
    this.creating.set(true);
    this.keys.create(this.projectId(), name).subscribe({
      next: (created) => {
        this.creating.set(false);
        this.form.reset();
        this.dialog
          .open<KeyCreatedDialog, CreatedApiKey, boolean>(KeyCreatedDialog, {
            data: created,
            disableClose: true,
            width: '640px',
          })
          .afterClosed()
          .subscribe((confirmed) => (confirmed ? this.keep(created) : this.discard(created)));
      },
      error: (err: unknown) => {
        this.creating.set(false);
        const apiError = toApiError(err);
        const fieldError = apiError.fieldErrors['name'];
        if (fieldError) {
          this.form.controls.name.setErrors({ server: fieldError });
        } else {
          this.snackBar.open(apiError.message, 'Dismiss', { duration: 6000 });
        }
      },
    });
  }

  /** Only a key the user confirmed they copied shows up in the list. The list never holds the full key. */
  private keep(created: CreatedApiKey): void {
    const { key: _key, ...listed } = created;
    this.items.update((items) => [{ ...listed, lastUsedAt: null, revokedAt: null }, ...items]);
  }

  /**
   * The backend generates and stores the key when it is created, so "undo" means revoking it right
   * away: it can never authenticate, and it never appears in the list.
   */
  private discard(created: CreatedApiKey): void {
    this.keys.revoke(this.projectId(), created.id).subscribe({
      next: () =>
        this.snackBar.open(`Discarded "${created.name}". The key was revoked.`, undefined, {
          duration: 4000,
        }),
      error: (err: unknown) => {
        // Couldn't revoke: show the key in the list so the user can revoke it manually.
        this.keep(created);
        this.snackBar.open(
          `Could not discard the key: ${toApiError(err).message} It is listed so you can revoke it.`,
          'Dismiss',
          { duration: 8000 },
        );
      },
    });
  }

  protected revoke(key: ApiKey): void {
    confirmAction(this.dialog, {
      title: `Revoke "${key.name}"?`,
      message: `Apps using the key ${key.prefix}… will get 401 from now on. This can't be undone.`,
      confirmLabel: 'Revoke key',
    })
      .pipe(
        filter(Boolean),
        switchMap(() => this.keys.revoke(this.projectId(), key.id)),
      )
      .subscribe({
        next: () => {
          const revokedAt = new Date().toISOString();
          this.items.update((items) =>
            items.map((k) => (k.id === key.id ? { ...k, revokedAt: k.revokedAt ?? revokedAt } : k)),
          );
          this.snackBar.open(`Revoked "${key.name}"`, undefined, { duration: 4000 });
        },
        error: (err: unknown) =>
          this.snackBar.open(toApiError(err).message, 'Dismiss', { duration: 6000 }),
      });
  }
}
