import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { AuthService } from './auth.service';

/** Pages behind login. Sends the user to /login and back here afterwards. */
export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  if (auth.token()) {
    return true;
  }
  return inject(Router).createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
};

/** Login and register: a logged-in user has nothing to do there. */
export const guestGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.token() ? inject(Router).createUrlTree(['/projects']) : true;
};

/**
 * Only in-app paths are followed after login, so a crafted link like
 * `/login?returnUrl=https://evil.example` can't send the user elsewhere.
 */
export function safeReturnUrl(value: string | null | undefined): string {
  if (!value || !value.startsWith('/') || value.startsWith('//') || value.startsWith('/\\')) {
    return '/projects';
  }
  if (value.startsWith('/login') || value.startsWith('/register')) {
    return '/projects';
  }
  return value;
}
