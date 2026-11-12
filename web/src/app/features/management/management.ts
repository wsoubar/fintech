import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { form, FormField, required, maxLength, validate } from '@angular/forms/signals';
import { Banking, FraudCase, uuid, uncertain, stateLabel } from '../../core/banking';
import {
  Transactions,
  Receipt,
  TransferReceipt,
  decimal,
  money,
  kindLabel,
} from '../../core/transactions';
import { Session, apiError } from '../../core/session';
import { Inquiry } from '../../shared/inquiry/inquiry';
@Component({
  selector: 'app-management',
  imports: [DatePipe, FormField, Inquiry],
  templateUrl: './management.html',
  styleUrl: './management.css',
})
export class Management {
  readonly api = inject(Banking);
  private readonly session = inject(Session);
  private readonly ledger = inject(Transactions);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly fraud = signal<FraudCase[]>([]);
  readonly fraudError = signal('');
  readonly fraudBusy = signal(false);
  readonly selected = signal<FraudCase | null>(null);
  readonly decision = signal<TransferReceipt | null>(null);
  readonly money = money;
  readonly kind = kindLabel;
  readonly state = stateLabel;
  readonly model = signal({ type: 'deposit', id: '', amount: '', reason: '' });
  readonly fields = form(this.model, (p) => {
    required(p.id);
    validate(p.id, ({ value }) =>
      uuid(value()) ? undefined : { kind: 'uuid', message: 'UUID inválido.' },
    );
    required(p.reason);
    maxLength(p.reason, 500);
  });
  readonly reason = signal({ reason: '' });
  readonly reasonForm = form(this.reason, (p) => {
    required(p.reason);
    maxLength(p.reason, 500);
  });
  async review() {
    if (
      this.busy() ||
      this.api.managerSending() ||
      this.api.managerIntent() ||
      this.fields().invalid()
    )
      return;
    const m = this.model(),
      reason = m.reason.trim();
    if (!reason) {
      this.error.set('Informe um motivo.');
      return;
    }
    if (m.type === 'deposit' && !decimal(m.amount)) {
      this.error.set('Informe um valor positivo com até duas casas.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.api.managerResult.set(null);
    const generation = this.api.generation;
    try {
      let review: { accountId: string; amount: string; originalId?: string } = {
        accountId: m.id.trim(),
        amount: decimal(m.amount)!,
      };
      if (m.type === 'deposit') {
        await this.api.get('/accounts/' + m.id.trim());
      } else {
        const r = await this.ledger.receipt(m.id.trim());
        if (r.kind !== 'DEPOSIT') {
          this.error.set('Somente depósitos podem ser estornados por este fluxo.');
          return;
        }
        review = { accountId: r.accountId, amount: r.amount, originalId: r.id };
        this.notice.set(
          'Estorno integral de ' + money(r.amount) + ' da conta ' + r.accountId + '.',
        );
      }
      if (generation !== this.api.generation) return;
      this.api.managerIntent.set({
        review,
        key: crypto.randomUUID(),
        path:
          m.type === 'deposit'
            ? '/admin/simulated-deposits'
            : '/admin/deposits/' + m.id.trim() + '/reversal',
        body:
          m.type === 'deposit'
            ? { accountId: m.id.trim(), amount: decimal(m.amount)!, reason }
            : { reason },
        uncertain: false,
      });
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  edit() {
    if (!this.api.managerSending() && !this.api.managerIntent()?.uncertain) {
      this.api.managerIntent.set(null);
      this.notice.set('');
    }
  }
  async confirm() {
    const intent = this.api.managerIntent();
    if (!intent || this.api.managerSending() || this.session.role() !== 'GERENTE') return;
    this.api.managerSending.set(true);
    this.error.set('');
    const generation = this.api.generation;
    try {
      const r = await this.api.managerSend(intent);
      if (generation !== this.api.generation) return;
      this.api.managerResult.set(r);
      this.api.managerIntent.set(null);
      this.fields().reset({ type: 'deposit', id: '', amount: '', reason: '' });
      this.notice.set('Operação registrada. Consulte o comprovante abaixo.');
    } catch (e) {
      if (generation !== this.api.generation) return;
      this.api.managerIntent.set({
        ...intent,
        uncertain: uncertain(e) || (e instanceof HttpErrorResponse && e.status === 409),
      });
      this.error.set(apiError(e));
    } finally {
      this.api.managerSending.set(false);
    }
  }
  async loadFraud() {
    if (this.fraudBusy()) return;
    this.fraudBusy.set(true);
    this.fraudError.set('');
    this.selected.set(null);
    try {
      this.fraud.set(await this.api.get<FraudCase[]>('/admin/fraud-cases'));
      this.api.fraudDecisionBlocked.set(false);
    } catch (e) {
      this.fraud.set([]);
      this.fraudError.set(
        e instanceof HttpErrorResponse && e.status === 403
          ? 'Seu usuário não está habilitado para análise em fraud_reviewers. O papel GERENTE, sozinho, não autoriza esta ação.'
          : apiError(e),
      );
    } finally {
      this.fraudBusy.set(false);
    }
  }
  select(r: FraudCase) {
    this.selected.set(r);
    this.reason.set({ reason: '' });
    this.decision.set(null);
  }
  async decide(approve: boolean) {
    const r = this.selected(),
      reason = this.reason().reason.trim();
    if (
      !r ||
      !reason ||
      this.reasonForm().invalid() ||
      this.fraudBusy() ||
      this.session.role() !== 'GERENTE' ||
      this.api.fraudDecisionBlocked()
    )
      return;
    this.fraudBusy.set(true);
    this.fraudError.set('');
    try {
      this.decision.set(
        await this.api.post<TransferReceipt>('/admin/fraud-cases/' + r.id + '/decision', {
          approve,
          reason,
        }),
      );
      this.selected.set(null);
    } catch (e) {
      this.selected.set(null);
      this.api.fraudDecisionBlocked.set(true);
      this.fraudError.set(apiError(e) + ' Atualize os casos antes de outra decisão.');
    } finally {
      this.fraudBusy.set(false);
    }
    if (!this.fraudError()) await this.loadFraud();
  }
}
