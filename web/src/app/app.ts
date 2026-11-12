import { Component, effect, inject, signal } from '@angular/core';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Banking } from './core/banking';
import { Transactions } from './core/transactions';
import { Session } from './core/session';
@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './app.html',
  styleUrl: './app.css',
})
export class App {
  readonly session = inject(Session);
  readonly dark = signal(false);
  readonly signingOut = signal(false);
  private readonly router = inject(Router);
  private readonly banking = inject(Banking);
  private readonly transactions = inject(Transactions);
  constructor() {
    effect(() => {
      if (!this.session.authenticated()) {
        this.transactions.clear();
        this.banking.clear();
      }
    });
  }
  async logout() {
    if (this.signingOut()) return;
    this.signingOut.set(true);
    await this.session.logout();
    await this.router.navigateByUrl('/entrar');
    this.signingOut.set(false);
  }
}
