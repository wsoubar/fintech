import { HttpErrorResponse } from '@angular/common/http';
import { Component, inject, signal } from '@angular/core';
import { Accounts, Balance, CustomerAccount } from '../../core/accounts';
import { apiError, Session } from '../../core/session';

@Component({ selector: 'app-account', templateUrl: './account.html', styleUrl: './account.css' })
export class Account {
  readonly session = inject(Session);
  private readonly api = inject(Accounts);
  readonly account = signal<CustomerAccount | null>(null);
  readonly balance = signal<Balance | null>(null);
  readonly missing = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly hidden = signal(false);
  constructor() {
    if (this.session.role() === 'CLIENTE') void this.load();
  }

  async load() {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.balance.set(null);
    this.missing.set(false);
    try {
      try {
        this.account.set(await this.api.me());
      } catch (error) {
        if (error instanceof HttpErrorResponse && error.status === 404) {
          this.account.set(null);
          this.missing.set(true);
          return;
        }
        throw error;
      }
      this.balance.set(await this.api.balance());
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.busy.set(false);
    }
  }

  async open() {
    if (this.busy() || !this.missing()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try {
      this.account.set(await this.api.open());
      this.missing.set(false);
    } catch (error) {
      // A lost response may still have created the account. Reconcile with GET before another POST.
      this.notice.set('Confira a situação da conta abaixo antes de tentar novamente.');
      if (!(error instanceof HttpErrorResponse) || (error.status !== 0 && error.status !== 409)) {
        this.notice.set(
          apiError(error) + ' Confira a situação da conta antes de tentar novamente.',
        );
      }
    } finally {
      this.busy.set(false);
    }
    await this.load();
  }

  money(value: string) {
    if (this.hidden()) return '••••••';
    // Formatting only; monetary calculations remain on the backend.
    const match = /^(-?)(\d+)(?:\.(\d{1,2}))?$/.exec(value);
    if (!match) return '—';
    const integer = new Intl.NumberFormat('pt-BR').format(BigInt(match[2]));
    return `${match[1]}R$ ${integer},${(match[3] ?? '').padEnd(2, '0')}`;
  }
}
