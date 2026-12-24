import { Component, computed, inject, input, signal } from '@angular/core';
import {
  AbstractControl,
  NonNullableFormBuilder,
  ReactiveFormsModule,
  ValidationErrors,
  Validators,
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { Router, RouterLink } from '@angular/router';
import { toApiError } from '../core/api-error';
import { safeReturnUrl } from '../core/auth/auth.guards';
import { AuthService } from '../core/auth/auth.service';

/** Login and register share one form; the route decides which (`data: { mode }`). */
@Component({
  selector: 'app-auth-page',
  imports: [
    ReactiveFormsModule,
    RouterLink,
    MatCardModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatButtonModule,
    MatProgressBarModule,
  ],
  templateUrl: './auth-page.html',
  styleUrl: './auth-page.scss',
})
export class AuthPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Bound from route data. */
  readonly mode = input<'login' | 'register'>('login');
  /** Bound from the query string. */
  readonly returnUrl = input<string>();
  readonly reason = input<string>();

  protected readonly isRegister = computed(() => this.mode() === 'register');
  protected readonly submitting = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly form = inject(NonNullableFormBuilder).group({
    email: ['', [Validators.required, Validators.email, Validators.maxLength(254)]],
    // Mirrors the backend's 8-character minimum for new accounts only: existing passwords are
    // whatever they are. The 72-byte maximum is checked server-side.
    password: [
      '',
      [
        Validators.required,
        (control: AbstractControl<string>): ValidationErrors | null =>
          this.isRegister() ? Validators.minLength(8)(control) : null,
      ],
    ],
  });

  protected submit(): void {
    if (this.form.invalid || this.submitting()) {
      this.form.markAllAsTouched();
      return;
    }
    const { email, password: value } = this.form.getRawValue();
    const request = this.isRegister()
      ? this.auth.register(email, value)
      : this.auth.login(email, value);
    this.submitting.set(true);
    this.error.set(null);
    request.subscribe({
      next: () => void this.router.navigateByUrl(safeReturnUrl(this.returnUrl())),
      error: (err: unknown) => {
        this.submitting.set(false);
        const apiError = toApiError(err);
        for (const [field, message] of Object.entries(apiError.fieldErrors)) {
          const control = this.form.get(field);
          control?.setErrors({ server: message });
          control?.markAsTouched();
        }
        this.error.set(Object.keys(apiError.fieldErrors).length ? null : apiError.message);
      },
    });
  }
}
