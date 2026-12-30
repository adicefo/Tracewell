import { Routes } from '@angular/router';
import { authGuard, guestGuard } from './core/auth/auth.guards';

// Every page is lazy-loaded; the initial bundle only holds the shell, auth and routing.
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'projects' },
  {
    path: 'login',
    title: 'Log in · Tracewell',
    canActivate: [guestGuard],
    data: { mode: 'login' },
    loadComponent: () => import('./auth/auth-page').then((m) => m.AuthPage),
  },
  {
    path: 'register',
    title: 'Create account · Tracewell',
    canActivate: [guestGuard],
    data: { mode: 'register' },
    loadComponent: () => import('./auth/auth-page').then((m) => m.AuthPage),
  },
  {
    path: 'projects',
    title: 'Projects · Tracewell',
    canActivate: [authGuard],
    loadComponent: () => import('./projects/project-list').then((m) => m.ProjectList),
  },
  {
    path: 'projects/:projectId',
    canActivate: [authGuard],
    loadComponent: () => import('./projects/project-shell').then((m) => m.ProjectShell),
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'logs' },
      {
        path: 'logs',
        title: 'Logs · Tracewell',
        loadComponent: () => import('./logs/log-explorer').then((m) => m.LogExplorer),
      },
      {
        path: 'live',
        title: 'Live tail · Tracewell',
        loadComponent: () => import('./livetail/live-tail-page').then((m) => m.LiveTailPage),
      },
      {
        path: 'errors',
        title: 'Errors · Tracewell',
        loadComponent: () => import('./errors/error-groups-page').then((m) => m.ErrorGroupsPage),
      },
      {
        path: 'errors/:groupId',
        title: 'Error group · Tracewell',
        loadComponent: () => import('./errors/error-group-detail').then((m) => m.ErrorGroupDetail),
      },
      {
        path: 'keys',
        title: 'API keys · Tracewell',
        loadComponent: () => import('./keys/api-keys-page').then((m) => m.ApiKeysPage),
      },
    ],
  },
  { path: '**', redirectTo: 'projects' },
];
