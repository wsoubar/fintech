import { inject } from '@angular/core';
import { CanActivateFn, CanDeactivateFn, Router, Routes } from '@angular/router';
import { Session } from './core/session';

export const sessionGuard: CanActivateFn = () =>
  inject(Session).authenticated() || inject(Router).parseUrl('/entrar');

export const clientGuard: CanActivateFn = () =>
  inject(Session).role() === 'CLIENTE' || inject(Router).parseUrl('/conta');

export const managerGuard: CanActivateFn = () =>
  inject(Session).role() === 'GERENTE' || inject(Router).parseUrl('/conta');
export const auditorGuard: CanActivateFn = () =>
  inject(Session).role() === 'AUDITOR' || inject(Router).parseUrl('/conta');
const recoveryGuard: CanDeactivateFn<import('./features/security/security').Security> = (
  component,
) => component.canLeave() || !inject(Session).authenticated();

export const routes: Routes = [
  { path: 'entrar', loadComponent: () => import('./features/auth/auth').then((m) => m.Auth) },
  { path: 'cadastro', loadComponent: () => import('./features/auth/auth').then((m) => m.Auth) },
  {
    path: 'conta',
    canActivate: [sessionGuard],
    loadComponent: () => import('./features/account/account').then((m) => m.Account),
  },
  {
    path: 'extrato',
    canActivate: [sessionGuard, clientGuard],
    loadComponent: () => import('./features/statement/statement').then((m) => m.Statement),
  },
  {
    path: 'pix',
    canActivate: [sessionGuard, clientGuard],
    loadComponent: () => import('./features/pix/pix').then((m) => m.Pix),
  },
  {
    path: 'agendamentos',
    canActivate: [sessionGuard, clientGuard],
    loadComponent: () => import('./features/schedules/schedules').then((m) => m.Schedules),
  },
  {
    path: 'limites',
    canActivate: [sessionGuard],
    loadComponent: () => import('./features/limits/limits').then((m) => m.Limits),
  },
  {
    path: 'seguranca',
    canActivate: [sessionGuard],
    canDeactivate: [recoveryGuard],
    loadComponent: () => import('./features/security/security').then((m) => m.Security),
  },
  {
    path: 'gerencia',
    canActivate: [sessionGuard, managerGuard],
    loadComponent: () => import('./features/management/management').then((m) => m.Management),
  },
  {
    path: 'auditoria',
    canActivate: [sessionGuard, auditorGuard],
    loadComponent: () => import('./features/audit/audit').then((m) => m.Audit),
  },
  { path: '', pathMatch: 'full', redirectTo: 'conta' },
  { path: '**', redirectTo: 'conta' },
];
