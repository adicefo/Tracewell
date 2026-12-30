import { Component, effect, inject, input, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTabsModule } from '@angular/material/tabs';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { toApiError } from '../core/api-error';
import { Project, ProjectService } from './project.service';

/**
 * Frame around one project's pages (logs, live tail, errors, keys). The pages only render once the project is known
 * to exist and belong to the user, so they don't each have to handle a 404.
 */
@Component({
  selector: 'app-project-shell',
  imports: [
    RouterLink,
    RouterLinkActive,
    RouterOutlet,
    MatButtonModule,
    MatIconModule,
    MatProgressBarModule,
    MatTabsModule,
  ],
  template: `
    @if (project(); as project) {
      <header class="page-header">
        <a mat-icon-button routerLink="/projects" aria-label="Back to projects">
          <mat-icon>arrow_back</mat-icon>
        </a>
        <h1>{{ project.name }}</h1>
      </header>
      <nav mat-tab-nav-bar [tabPanel]="panel">
        <a
          mat-tab-link
          routerLink="logs"
          routerLinkActive
          #logs="routerLinkActive"
          [active]="logs.isActive"
        >
          Logs
        </a>
        <a
          mat-tab-link
          routerLink="live"
          routerLinkActive
          #live="routerLinkActive"
          [active]="live.isActive"
        >
          Live tail
        </a>
        <a
          mat-tab-link
          routerLink="errors"
          routerLinkActive
          #errors="routerLinkActive"
          [active]="errors.isActive"
        >
          Errors
        </a>
        <a
          mat-tab-link
          routerLink="keys"
          routerLinkActive
          #keys="routerLinkActive"
          [active]="keys.isActive"
        >
          API keys
        </a>
      </nav>
      <mat-tab-nav-panel #panel>
        <router-outlet />
      </mat-tab-nav-panel>
    } @else if (error()) {
      <div class="state" role="alert">
        <mat-icon>{{ notFound() ? 'search_off' : 'error' }}</mat-icon>
        <p>{{ error() }}</p>
        <a mat-stroked-button routerLink="/projects">Back to projects</a>
      </div>
    } @else {
      <mat-progress-bar mode="indeterminate" />
    }
  `,
  styles: `
    mat-tab-nav-panel {
      display: block;
      padding-top: 16px;
    }
  `,
})
export class ProjectShell {
  private readonly projects = inject(ProjectService);

  /** Bound from the `:projectId` route parameter. */
  readonly projectId = input.required<string>();

  protected readonly project = signal<Project | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly notFound = signal(false);

  constructor() {
    effect((onCleanup) => {
      const id = this.projectId();
      this.project.set(null);
      this.error.set(null);
      const request = this.projects.get(id).subscribe({
        next: (project) => this.project.set(project),
        error: (err: unknown) => {
          const apiError = toApiError(err);
          // The backend answers 404 for other users' projects too, and so does an invalid UUID (400).
          const missing = apiError.status === 404 || apiError.status === 400;
          this.notFound.set(missing);
          this.error.set(missing ? 'Project not found.' : apiError.message);
        },
      });
      onCleanup(() => request.unsubscribe());
    });
  }
}
