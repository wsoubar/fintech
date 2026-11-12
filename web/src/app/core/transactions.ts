import { HttpClient } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
export interface Entry {
  operationId: string;
  kind: string;
  side: string;
  amount: string;
  createdAt: string;
}
export interface Receipt {
  id: string;
  kind: string;
  accountId: string;
  amount: string;
  reversalOf: string | null;
  createdAt: string;
  destinationAccountId: string | null;
}
export interface PixKey {
  key: string;
  accountId: string;
  createdAt: string;
}
export interface TransferReceipt {
  id: string;
  status: string;
  sourceAccountId: string;
  destinationAccountId: string;
  destinationKey: string;
  amount: string;
  description: string;
  createdAt: string;
}
export interface TransferIntent {
  key: string;
  body: { destinationKey: string; amount: string; description: string };
  accountId: string;
  uncertain: boolean;
}
export function money(value: string) {
  const match = /^(-?)(\d+)(?:\.(\d{1,2}))?$/.exec(value);
  return match
    ? `${match[1]}R$ ${new Intl.NumberFormat('pt-BR').format(BigInt(match[2]))},${(match[3] ?? '').padEnd(2, '0')}`
    : '—';
}
export function decimal(value: string): string | null {
  const match = /^(\d{1,17})(?:[,.](\d{1,2}))?$/.exec(value.trim());
  if (!match) return null;
  const amount = `${BigInt(match[1])}.${(match[2] ?? '').padEnd(2, '0')}`;
  return BigInt(amount.replace('.', '')) > 0n ? amount : null;
}
export function kindLabel(value: string) {
  return (
    (
      { TRANSFER: 'Pix interno', DEPOSIT: 'Depósito simulado', REVERSAL: 'Estorno' } as Record<
        string,
        string
      >
    )[value] ?? value
  );
}
export function statusLabel(value: string) {
  return (
    (
      {
        COMPLETED: 'Concluída',
        AWAITING_REVIEW: 'Em análise',
        REJECTED: 'Rejeitada',
        EXPIRED: 'Expirada',
      } as Record<string, string>
    )[value] ?? value
  );
}
@Injectable({ providedIn: 'root' })
export class Transactions {
  private readonly http = inject(HttpClient);
  generation = 0;
  clear() {
    this.generation++;
    this.intent.set(null);
    this.result.set(null);
  }
  // Memory only: the same immutable intent survives navigation while this session is active.
  readonly sending = signal(false);
  readonly result = signal<TransferReceipt | null>(null);
  readonly intent = signal<TransferIntent | null>(null);
  statement(page: number) {
    return firstValueFrom(
      this.http.get<Entry[]>('/api/v1/accounts/me/statement', { params: { page, size: 20 } }),
    );
  }
  receipt(id: string) {
    return firstValueFrom(this.http.get<Receipt>(`/api/v1/operations/${encodeURIComponent(id)}`));
  }
  keys() {
    return firstValueFrom(this.http.get<PixKey[]>('/api/v1/pix-keys/me'));
  }
  createKey() {
    return firstValueFrom(this.http.post<PixKey>('/api/v1/pix-keys', {}));
  }
  resolve(key: string) {
    return firstValueFrom(this.http.get<PixKey>(`/api/v1/pix-keys/${encodeURIComponent(key)}`));
  }
  transfer(intent: TransferIntent) {
    return firstValueFrom(
      this.http.post<TransferReceipt>('/api/v1/transfers', intent.body, {
        headers: { 'Idempotency-Key': intent.key },
      }),
    );
  }
  transferReceipt(id: string) {
    return firstValueFrom(
      this.http.get<TransferReceipt>(`/api/v1/transfers/${encodeURIComponent(id)}`),
    );
  }
}
