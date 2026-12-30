import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';

/**
 * Adds the JWT to API calls and ends the session when the backend rejects it (expired, or signed
 * with a key from before a server restart). Login and register never get a token: they don't need one.
 */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  if (!request.url.startsWith('/api/') || request.url.startsWith('/api/auth/')) {
    return next(request);
  }
  const auth = inject(AuthService);
  const router = inject(Router);
  const token = auth.token();
  const authorized = token
    ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
    : request;
  return next(authorized).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse && error.status === 401) {
        endExpiredSession(auth, router);
      }
      return throwError(() => error);
    }),
  );
};

/**
 * Logs out and sends the user to the login page, which brings them back here afterwards. Also used by
 * requests that bypass HttpClient (the live tail stream).
 */
export function endExpiredSession(auth: AuthService, router: Router): void {
  auth.logout();
  void router.navigate(['/login'], {
    queryParams: { returnUrl: router.url, reason: 'expired' },
  });
}
