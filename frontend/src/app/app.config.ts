import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter, withComponentInputBinding, withRouterConfig } from '@angular/router';
import { routes } from './app.routes';
import { authInterceptor } from './core/auth/auth.interceptor';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideHttpClient(withFetch(), withInterceptors([authInterceptor])),
    provideRouter(
      routes,
      // Route params, query params and route data become component inputs (e.g. `projectId`).
      withComponentInputBinding(),
      // Child pages (logs, errors, keys) see the parent's `:projectId` too.
      withRouterConfig({ paramsInheritanceStrategy: 'always' }),
    ),
  ],
};
