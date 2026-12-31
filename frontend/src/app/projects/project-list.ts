import { DatePipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Router, RouterLink } from '@angular/router';
import { filter, switchMap } from 'rxjs';
import { toApiError } from '../core/api-error';
import { confirmAction } from '../core/confirm-dialog';
import { Project, ProjectService } from './project.service';

// Accent hues for the cards. Picked from the project id so a project keeps its color.
const ACCENT_HUES = [262, 200, 165, 28, 340, 230, 95, 12];

@Component({
  selector: 'app-project-list',
  imports: [
    DatePipe,
    ReactiveFormsModule,
    RouterLink,
    MatButtonModule,
    MatCardModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressBarModule,
    MatTooltipModule,
  ],
  templateUrl: './project-list.html',
  styleUrl: './project-list.scss',
})
export class ProjectList {
  protected accent(project: Project): string {
    let hash = 0;
    for (const char of project.id) {
      hash = (hash * 31 + char.charCodeAt(0)) >>> 0;
    }
    return `hsl(${ACCENT_HUES[hash % ACCENT_HUES.length]} 65% 48%)`;
  }

  private readonly projects = inject(ProjectService);
  private readonly router = inject(Router);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);

  protected readonly items = signal<Project[]>([]);
  private readonly query = signal('');
  protected readonly sortDirection = signal<'asc' | 'desc' | null>(null);
  protected readonly filteredItems = computed(() => {
    const text = this.query().toLowerCase();
    const matching = this.items().filter((p) => p.name.toLowerCase().includes(text));
    const direction = this.sortDirection();
    if (!direction) {
      return matching;
    }
    const sign = direction === 'asc' ? 1 : -1;
    return matching.sort((a, b) => sign * a.name.localeCompare(b.name));
  });
  protected readonly loading = signal(true);
  protected readonly loadError = signal<string | null>(null);
  protected readonly creating = signal(false);

  protected readonly form = inject(NonNullableFormBuilder).group({
    name: ['', [Validators.required, Validators.maxLength(100)]],
  });
  
  protected readonly searchForm = inject(NonNullableFormBuilder).group({
    query: [''],
  });

  constructor() {
    this.load();
  }

  protected load(): void {
    this.loading.set(true);
    this.loadError.set(null);
    this.projects.list().subscribe({
      next: (projects) => {
        this.items.set(projects);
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
    this.projects.create(name).subscribe({
      next: (project) => {
        this.creating.set(false);
        // A new project has no keys yet, so that is the useful next step.
        void this.router.navigate(['/projects', project.id, 'keys']);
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

  protected search(): void {
    this.query.set(this.searchForm.controls.query.value.trim());
  }

  protected toggleSort(): void {
    this.sortDirection.update((d) => (d === null ? 'asc' : d === 'asc' ? 'desc' : null));
  }

  protected delete(project: Project): void {
    confirmAction(this.dialog, {
      title: `Delete "${project.name}"?`,
      message:
        'This permanently deletes the project, all of its API keys and all of its logs. ' +
        'Apps still sending with its keys will be rejected.',
      confirmLabel: 'Delete project',
    })
      .pipe(
        filter(Boolean),
        switchMap(() => this.projects.delete(project.id)),
      )
      .subscribe({
        next: () => {
          this.items.update((items) => items.filter((p) => p.id !== project.id));
          this.snackBar.open(`Deleted "${project.name}"`, undefined, { duration: 4000 });
        },
        error: (err: unknown) =>
          this.snackBar.open(toApiError(err).message, 'Dismiss', { duration: 6000 }),
      });
  }
}
