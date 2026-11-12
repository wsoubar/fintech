import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { form, FormField, required, maxLength, validate } from '@angular/forms/signals';
import { Banking, Schedule, dueInstant, uuid, uncertain, stateLabel } from '../../core/banking';
import { Transactions, decimal, money } from '../../core/transactions';
import { Accounts } from '../../core/accounts';
import { apiError } from '../../core/session';
@Component({
  selector: 'app-schedules',
  imports: [DatePipe, FormField],
  templateUrl: './schedules.html',
  styleUrl: './schedules.css',
})
export class Schedules {
  readonly api = inject(Banking);
  private readonly pix = inject(Transactions);
  private readonly accounts = inject(Accounts);
  readonly rows = signal<Schedule[]>([]);
  readonly selected = signal<Schedule | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly review = signal<{
    destinationKey: string;
    accountId: string;
    amount: string;
    description: string;
    dueAt: string;
  } | null>(null);
  readonly money = money;
  readonly state = stateLabel;
  readonly model = signal({ key: '', amount: '', description: '', local: '', offset: '-03:00' });
  readonly fields = form(this.model, (p) => {
    required(p.key);
    validate(p.key, ({ value }) =>
      uuid(value()) ? undefined : { kind: 'uuid', message: 'Chave UUID inválida.' },
    );
    required(p.amount);
    validate(p.amount, ({ value }) =>
      decimal(value())
        ? undefined
        : { kind: 'money', message: 'Informe um valor positivo com até duas casas.' },
    );
    maxLength(p.description, 500);
    required(p.local);
    required(p.offset);
  });
  readonly lookup = signal({ id: '' });
  readonly lookupForm = form(this.lookup, (p) => {
    required(p.id);
    validate(p.id, ({ value }) =>
      uuid(value()) ? undefined : { kind: 'uuid', message: 'UUID inválido.' },
    );
  });
  constructor() {
    void this.load();
  }
  async load() {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      this.rows.set(await this.api.schedules());
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  async prepare() {
    if (
      this.busy() ||
      this.api.scheduleSending() ||
      this.api.scheduleUncertain() ||
      this.fields().invalid()
    )
      return;
    const m = this.model();
    const dueAt = dueInstant(m.local, m.offset);
    if (!dueAt || Date.parse(dueAt) <= Date.now()) {
      this.error.set('Informe uma data futura e um offset válido, como -03:00.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    try {
      const [target, source] = await Promise.all([
        this.pix.resolve(m.key.trim()),
        this.accounts.me(),
      ]);
      if (target.accountId === source.id) {
        this.error.set('Escolha uma conta diferente da sua.');
        return;
      }
      this.review.set({
        destinationKey: target.key,
        accountId: target.accountId,
        amount: decimal(m.amount)!,
        description: m.description.trim(),
        dueAt,
      });
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  async create() {
    const r = this.review();
    if (!r || this.api.scheduleSending() || this.api.scheduleUncertain()) return;
    this.api.scheduleSending.set(true);
    this.error.set('');
    const generation = this.api.generation;
    try {
      const { accountId: _, ...body } = r;
      const result = await this.api.post<Schedule>('/schedules', body);
      if (generation !== this.api.generation) return;
      this.selected.set(result);
      this.review.set(null);
      this.fields().reset({ key: '', amount: '', description: '', local: '', offset: '-03:00' });
      this.notice.set('Agendamento criado. Nenhum saldo foi reservado.');
      await this.load();
    } catch (e) {
      if (generation !== this.api.generation) return;
      this.error.set(apiError(e));
      if (uncertain(e)) {
        this.api.scheduleUncertain.set(true);
        this.review.set(null);
      }
    } finally {
      this.api.scheduleSending.set(false);
    }
  }
  async inspect(id: string) {
    if (this.busy() || !uuid(id)) return;
    this.busy.set(true);
    this.error.set('');
    try {
      this.selected.set(await this.api.schedule(id.trim()));
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  async cancel(id: string) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const result = await this.api.cancel(id);
      this.selected.set(result);
      this.rows.update((rows) => rows.map((r) => (r.id === id ? result : r)));
    } catch (e) {
      this.error.set(apiError(e) + ' Atualize o agendamento para conferir a situação.');
    } finally {
      this.busy.set(false);
    }
  }
}
