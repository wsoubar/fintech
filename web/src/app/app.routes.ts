import { inject } from '@angular/core';
import { CanActivateFn, Router, Routes } from '@angular/router';
import { Session } from './core/session';

export const sessionGuard: CanActivateFn = () =>
  inject(Session).authenticated() || inject(Router).parseUrl('/entrar');

export const routes: Routes = [
  { path: 'entrar', loadComponent: () => import('./features/auth/auth').then((m) => m.Auth) },
  { path: 'cadastro', loadComponent: () => import('./features/auth/auth').then((m) => m.Auth) },
  {
    path: 'conta',
    canActivate: [sessionGuard],
    loadComponent: () => import('./features/account/account').then((m) => m.Account),
  },
  { path: '', pathMatch: 'full', redirectTo: 'conta' },
  { path: '**', redirectTo: 'conta' },
];
