import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { form, FormField, required, validate, maxLength } from '@angular/forms/signals';
import { Banking, LimitRequest, stateLabel, uncertain } from '../../core/banking';
import { Session, apiError } from '../../core/session';
import { decimal, money } from '../../core/transactions';
@Component({
  selector: 'app-limits',
  imports: [DatePipe, FormField],
  templateUrl: './limits.html',
  styleUrl: './limits.css',
})
export class Limits {
  readonly api = inject(Banking);
  readonly session = inject(Session);
  readonly rows = signal<LimitRequest[]>([]);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly selected = signal<LimitRequest | null>(null);
  readonly money = money;
  readonly state = stateLabel;
  readonly hasPending = () => this.rows().some((r) => r.status === 'PENDING');
  readonly model = signal({ perOperation: '', daily: '' });
  readonly fields = form(this.model, (p) => {
    required(p.perOperation);
    required(p.daily);
    validate(p.perOperation, ({ value }) =>
      decimal(value()) ? undefined : { kind: 'money', message: 'Valor inválido.' },
    );
    validate(p.daily, ({ value }) =>
      decimal(value()) ? undefined : { kind: 'money', message: 'Valor inválido.' },
    );
  });
  readonly reason = signal({ reason: '' });
  readonly reasonForm = form(this.reason, (p) => {
    required(p.reason);
    maxLength(p.reason, 500);
  });
  constructor() {
    void this.load();
  }
  async load() {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      this.rows.set(await this.api.limits(this.session.role() !== 'CLIENTE'));
      this.api.limitDecisionBlocked.set(false);
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  async create() {
    if (
      this.session.role() !== 'CLIENTE' ||
      this.busy() ||
      this.api.limitSending() ||
      this.api.limitUncertain() ||
      this.fields().invalid()
    )
      return;
    const m = this.model();
    const perOperation = decimal(m.perOperation)!,
      daily = decimal(m.daily)!;
    if (BigInt(daily.replace('.', '')) < BigInt(perOperation.replace('.', ''))) {
      this.error.set('O limite diário deve ser maior ou igual ao limite por operação.');
      return;
    }
    this.api.limitSending.set(true);
    this.error.set('');
    const generation = this.api.generation;
    try {
      await this.api.post<LimitRequest>('/accounts/me/limit-requests', { perOperation, daily });
      if (generation !== this.api.generation) return;
      this.notice.set('Solicitação enviada para análise.');
      this.fields().reset({ perOperation: '', daily: '' });
      await this.load();
    } catch (e) {
      if (generation !== this.api.generation) return;
      this.error.set(apiError(e));
      if (uncertain(e)) this.api.limitUncertain.set(true);
    } finally {
      this.api.limitSending.set(false);
    }
  }
  select(r: LimitRequest) {
    this.selected.set(r);
    this.reason.set({ reason: '' });
  }
  async decide(approve: boolean) {
    const r = this.selected(),
      reason = this.reason().reason.trim();
    if (
      this.api.limitDecisionBlocked() ||
      this.session.role() !== 'GERENTE' ||
      !r ||
      !reason ||
      this.reasonForm().invalid() ||
      this.busy()
    )
      return;
    this.busy.set(true);
    this.error.set('');
    try {
      const result = await this.api.post<LimitRequest>(
        '/admin/limit-requests/' + r.id + '/decision',
        { approve, reason },
      );
      this.selected.set(null);
      this.rows.update((rows) => rows.map((v) => (v.id === r.id ? result : v)));
      this.notice.set('Decisão registrada.');
    } catch (e) {
      this.selected.set(null);
      this.api.limitDecisionBlocked.set(true);
      this.error.set(apiError(e) + ' Atualize a lista antes de decidir novamente.');
    } finally {
      this.busy.set(false);
    }
  }
}
