import { Component, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { form, FormField, required, maxLength, validate } from '@angular/forms/signals';
import { Accounts } from '../../core/accounts';
import { Session, apiError } from '../../core/session';
import {
  Transactions,
  PixKey,
  TransferReceipt,
  money,
  decimal,
  statusLabel,
} from '../../core/transactions';
@Component({
  selector: 'app-pix',
  imports: [DatePipe, FormField],
  templateUrl: './pix.html',
  styleUrl: './pix.css',
})
export class Pix {
  readonly api = inject(Transactions);
  private readonly accounts = inject(Accounts);
  private readonly session = inject(Session);
  readonly keys = signal<PixKey[]>([]);
  private readonly loading = signal(false);
  readonly busy = computed(() => this.loading() || this.api.sending());
  readonly error = signal('');
  readonly notice = signal('');
  readonly result = this.api.result;
  readonly model = signal({ key: '', amount: '', description: '' });
  readonly fields = form(this.model, (p) => {
    required(p.key);
    validate(p.key, ({ value }) =>
      /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value().trim())
        ? undefined
        : { kind: 'key', message: 'Informe uma chave aleatória UUID válida.' },
    );
    required(p.amount);
    validate(p.amount, ({ value }) =>
      decimal(value())
        ? undefined
        : {
            kind: 'amount',
            message:
              'Informe um valor positivo, sem separador de milhar e com até duas casas decimais.',
          },
    );
    maxLength(p.description, 500);
  });
  readonly lookupModel = signal({ id: '' });
  readonly lookupForm = form(this.lookupModel, (p) => {
    required(p.id);
    validate(p.id, ({ value }) =>
      /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value().trim())
        ? undefined
        : { kind: 'id', message: 'Informe um identificador UUID válido.' },
    );
  });
  async lookup() {
    if (this.busy() || this.lookupForm().invalid()) return;
    this.loading.set(true);
    this.error.set('');
    const generation = this.api.generation;
    try {
      const result = await this.api.transferReceipt(this.lookupModel().id.trim());
      if (generation === this.api.generation) this.result.set(result);
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.loading.set(false);
    }
  }
  readonly money = money;
  readonly status = statusLabel;
  constructor() {
    void this.loadKeys();
  }
  async loadKeys() {
    if (this.busy()) return;
    this.loading.set(true);
    this.error.set('');
    try {
      this.keys.set(await this.api.keys());
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.loading.set(false);
    }
  }
  async createKey() {
    if (this.busy()) return;
    this.loading.set(true);
    this.error.set('');
    try {
      const key = await this.api.createKey();
      this.keys.set([key]);
    } catch (error) {
      this.error.set(apiError(error) + ' Atualize as chaves antes de tentar novamente.');
    } finally {
      this.loading.set(false);
    }
  }
  async review() {
    if (this.busy() || this.fields().invalid() || this.api.intent()) return;
    this.loading.set(true);
    this.error.set('');
    this.result.set(null);
    this.notice.set('');
    const data = this.model();
    const generation = this.api.generation;
    try {
      const [destination, source] = await Promise.all([
        this.api.resolve(data.key.trim()),
        this.accounts.me(),
      ]);
      if (generation !== this.api.generation) return;
      if (destination.accountId === source.id) {
        this.error.set('Escolha uma conta de destino diferente da sua.');
        return;
      }
      this.api.intent.set({
        key: crypto.randomUUID(),
        body: {
          destinationKey: destination.key,
          amount: decimal(data.amount)!,
          description: data.description.trim(),
        },
        accountId: destination.accountId,
        uncertain: false,
      });
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.loading.set(false);
    }
  }
  async confirm() {
    const intent = this.api.intent();
    if (this.busy() || !intent) return;
    this.api.sending.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      const result = await this.api.transfer(intent);
      if (!this.session.authenticated() || this.api.intent()?.key !== intent.key) return;
      this.notice.set('');
      this.result.set(result);
      this.api.intent.set(null);
      this.model.set({ key: '', amount: '', description: '' });
      this.fields().reset();
    } catch (error) {
      if (!this.session.authenticated() || this.api.intent()?.key !== intent.key) return;
      const uncertain =
        !(error instanceof HttpErrorResponse) ||
        error.status === 0 ||
        error.status === 408 ||
        error.status >= 500 ||
        error.status === 409;
      this.api.intent.set({ ...intent, uncertain });
      this.error.set(apiError(error));
      if (uncertain)
        this.notice.set(
          'O resultado não foi confirmado. Reenvie esta mesma transferência com segurança usando o botão abaixo. Não inicie outra transferência nem recarregue a página antes de conferir o resultado.',
        );
    } finally {
      this.api.sending.set(false);
    }
  }
  async refreshResult() {
    const result = this.result();
    if (this.busy() || !result) return;
    this.loading.set(true);
    this.error.set('');
    const generation = this.api.generation;
    try {
      const updated = await this.api.transferReceipt(result.id);
      if (generation === this.api.generation) this.result.set(updated);
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.loading.set(false);
    }
  }
  edit() {
    if (!this.busy() && !this.api.intent()?.uncertain) {
      this.api.intent.set(null);
      this.error.set('');
    }
  }
}
