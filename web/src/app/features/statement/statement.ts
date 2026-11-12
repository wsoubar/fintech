import { Component, computed, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { form, FormField } from '@angular/forms/signals';
import { Transactions, Entry, Receipt, money, kindLabel } from '../../core/transactions';
import { apiError } from '../../core/session';
@Component({
  selector: 'app-statement',
  imports: [DatePipe, FormField],
  templateUrl: './statement.html',
  styleUrl: './statement.css',
})
export class Statement {
  private readonly api = inject(Transactions);
  readonly entries = signal<Entry[]>([]);
  readonly page = signal(0);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly receipt = signal<Receipt | null>(null);
  readonly receiptBusy = signal(false);
  readonly receiptError = signal('');
  readonly filters = signal({ side: '', kind: '' });
  readonly filterForm = form(this.filters);
  readonly visible = computed(() =>
    this.entries().filter(
      (e) =>
        (!this.filters().side || e.side === this.filters().side) &&
        (!this.filters().kind || e.kind === this.filters().kind),
    ),
  );
  readonly money = money;
  readonly kind = kindLabel;
  private receiptRequest = 0;
  constructor() {
    void this.load(0);
  }
  async load(page: number) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const rows = await this.api.statement(page);
      this.entries.set(rows);
      this.page.set(page);
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.busy.set(false);
    }
  }
  async showReceipt(id: string) {
    const request = ++this.receiptRequest;
    this.receipt.set(null);
    this.receiptError.set('');
    this.receiptBusy.set(true);
    try {
      const receipt = await this.api.receipt(id);
      if (request === this.receiptRequest) this.receipt.set(receipt);
    } catch (error) {
      if (request === this.receiptRequest) this.receiptError.set(apiError(error));
    } finally {
      if (request === this.receiptRequest) this.receiptBusy.set(false);
    }
  }
}
