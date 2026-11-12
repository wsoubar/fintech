import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { form, FormField, required, validate } from '@angular/forms/signals';
import { Banking, uuid } from '../../core/banking';
import { Receipt, money, kindLabel } from '../../core/transactions';
import { CustomerAccount } from '../../core/accounts';
import { apiError } from '../../core/session';
@Component({
  selector: 'app-inquiry',
  imports: [DatePipe, FormField],
  templateUrl: './inquiry.html',
  styleUrl: './inquiry.css',
})
export class Inquiry {
  private readonly api = inject(Banking);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly account = signal<CustomerAccount | null>(null);
  readonly receipt = signal<Receipt | null>(null);
  readonly money = money;
  readonly kind = kindLabel;
  readonly model = signal({ type: 'account', id: '' });
  readonly fields = form(this.model, (p) => {
    required(p.id);
    validate(p.id, ({ value }) =>
      uuid(value()) ? undefined : { kind: 'uuid', message: 'UUID inválido.' },
    );
  });
  async search() {
    if (this.busy() || this.fields().invalid()) return;
    this.busy.set(true);
    this.error.set('');
    this.account.set(null);
    this.receipt.set(null);
    const m = this.model();
    try {
      if (m.type === 'account')
        this.account.set(await this.api.get<CustomerAccount>('/accounts/' + m.id.trim()));
      else this.receipt.set(await this.api.get<Receipt>('/operations/' + m.id.trim()));
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
}
