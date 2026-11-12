import { Component, inject, signal } from '@angular/core';
import { form, FormField, required, maxLength, pattern } from '@angular/forms/signals';
import { Router } from '@angular/router';
import { Banking, uncertain } from '../../core/banking';
import { Session, apiError } from '../../core/session';
@Component({
  selector: 'app-security',
  imports: [FormField],
  templateUrl: './security.html',
  styleUrl: './security.css',
})
export class Security {
  private readonly api = inject(Banking);
  private readonly session = inject(Session);
  private readonly router = inject(Router);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly setup = signal<{ secret: string; uri: string } | null>(null);
  readonly codes = signal<string[]>([]);
  readonly lost = signal(false);
  readonly showPassword = signal(false);
  readonly model = signal({ password: '', factor: '' });
  readonly fields = form(this.model, (p) => {
    required(p.password);
    maxLength(p.password, 128);
    maxLength(p.factor, 22);
  });
  readonly confirmModel = signal({ code: '' });
  readonly confirmForm = form(this.confirmModel, (p) => {
    required(p.code);
    pattern(p.code, /^[0-9]{6}$/);
  });
  async start() {
    if (this.busy() || this.fields().invalid() || this.lost() || this.codes().length) return;
    this.busy.set(true);
    this.error.set('');
    try {
      this.setup.set(
        await this.api.post<{ secret: string; uri: string }>('/auth/totp/start', this.model()),
      );
      this.fields().reset({ password: '', factor: '' });
    } catch (e) {
      this.error.set(apiError(e));
    } finally {
      this.busy.set(false);
    }
  }
  async confirm() {
    if (this.busy() || this.confirmForm().invalid() || !this.setup() || this.lost()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const r = await this.api.post<{ recoveryCodes: string[] }>(
        '/auth/totp/confirm',
        this.confirmModel(),
      );
      this.codes.set(r.recoveryCodes);
      this.setup.set(null);
      this.confirmForm().reset({ code: '' });
    } catch (e) {
      this.error.set(apiError(e));
      if (uncertain(e)) {
        this.lost.set(true);
        this.setup.set(null);
        this.error.set(
          'A ativação pode ter sido concluída, mas os códigos de recuperação não foram recebidos. Não repita a confirmação. Entre novamente com o aplicativo autenticador e reconfigure TOTP para gerar novos códigos.',
        );
      }
    } finally {
      this.busy.set(false);
    }
  }
  async finish() {
    this.codes.set([]);
    this.setup.set(null);
    this.fields().reset({ password: '', factor: '' });
    await this.session.logout();
    await this.router.navigateByUrl('/entrar');
  }
  canLeave() {
    return !this.busy() && !this.codes().length && !this.lost();
  }
}
