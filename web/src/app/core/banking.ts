import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Receipt } from './transactions';
export const uuid = (v: string) => /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(v.trim());
export const uncertain = (e: unknown) =>
  !(e instanceof HttpErrorResponse) || e.status === 0 || e.status === 408 || e.status >= 500;
export function stateLabel(s: string) {
  return (
    (
      {
        PENDING: 'Pendente',
        REVIEW: 'Em análise',
        COMPLETED: 'Concluído',
        FAILED: 'Falhou',
        CANCELLED: 'Cancelado',
        APPROVED: 'Aprovado',
        REJECTED: 'Rejeitado',
        EXPIRED: 'Expirado',
      } as Record<string, string>
    )[s] ?? s
  );
}
// An explicit numeric offset makes the chosen wall-clock time unambiguous, independently of the browser timezone.
export function dueInstant(local: string, offset: string): string | null {
  if (
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(local) ||
    !/^[+-](0\d|1[0-4]):[0-5]\d$/.test(offset) ||
    (offset.slice(1, 3) === '14' && offset.slice(4) !== '00')
  )
    return null;
  const wall = new Date(local + ':00Z');
  if (!Number.isFinite(wall.getTime()) || wall.toISOString().slice(0, 16) !== local) return null;
  const result = new Date(local + ':00' + offset);
  return Number.isFinite(result.getTime()) ? result.toISOString() : null;
}
export interface Schedule {
  id: string;
  destinationKey: string;
  amount: string;
  description: string;
  dueAt: string;
  status: string;
  operationId: string | null;
  failure: string | null;
  fraudCaseId: string | null;
}
export interface LimitRequest {
  id: string;
  accountId: string;
  perOperation: string;
  daily: string;
  status: string;
  createdAt: string;
  decidedBy: string | null;
  decidedAt: string | null;
  decisionReason: string | null;
}
export interface FraudCase {
  id: string;
  source_account_id: string;
  destination_account_id: string;
  amount: string;
  rules: string;
  status: string;
  created_at: string;
  expires_at: string;
  operation_id: string | null;
  decision_reason: string | null;
}
export interface AuditEvent {
  id: string;
  actor_id: string | null;
  action: string;
  resource: string;
  resource_id: string | null;
  occurred_at: string;
  result: string;
  correlation_id: string;
  origin: string;
}
export interface ManagerIntent {
  review: { accountId: string; amount: string; originalId?: string };
  key: string;
  path: string;
  body: { accountId?: string; amount?: string; reason: string };
  uncertain: boolean;
}
@Injectable({ providedIn: 'root' })
export class Banking {
  private readonly http = inject(HttpClient);
  generation = 0;
  readonly limitDecisionBlocked = signal(false);
  readonly fraudDecisionBlocked = signal(false);
  readonly managerIntent = signal<ManagerIntent | null>(null);
  readonly managerResult = signal<Receipt | null>(null);
  readonly managerSending = signal(false);
  readonly scheduleUncertain = signal(false);
  readonly scheduleSending = signal(false);
  readonly limitUncertain = signal(false);
  readonly limitSending = signal(false);
  clear() {
    this.generation++;
    this.limitDecisionBlocked.set(false);
    this.fraudDecisionBlocked.set(false);
    this.managerIntent.set(null);
    this.managerResult.set(null);
    this.scheduleUncertain.set(false);
    this.limitUncertain.set(false);
  }
  get<T>(path: string, params: Record<string, string | number> = {}) {
    return firstValueFrom(this.http.get<T>('/api/v1' + path, { params }));
  }
  post<T>(path: string, body: unknown) {
    return firstValueFrom(this.http.post<T>('/api/v1' + path, body));
  }
  schedules() {
    return this.get<Schedule[]>('/schedules');
  }
  schedule(id: string) {
    return this.get<Schedule>('/schedules/' + encodeURIComponent(id));
  }
  cancel(id: string) {
    return this.post<Schedule>('/schedules/' + encodeURIComponent(id) + '/cancel', {});
  }
  limits(admin = false) {
    return this.get<LimitRequest[]>(
      admin ? '/admin/limit-requests' : '/accounts/me/limit-requests',
    );
  }
  managerSend(i: ManagerIntent) {
    return firstValueFrom(
      this.http.post<Receipt>('/api/v1' + i.path, i.body, {
        headers: { 'Idempotency-Key': i.key },
      }),
    );
  }
}
