import { Component, computed, inject, signal } from '@angular/core';
import { FormField, form, required, email, minLength, maxLength } from '@angular/forms/signals';
import { Router, RouterLink } from '@angular/router';
import { apiError, Session } from '../../core/session';

@Component({
  selector: 'app-auth',
  imports: [FormField, RouterLink],
  templateUrl: './auth.html',
  styleUrl: './auth.css',
})
export class Auth {
  readonly session = inject(Session);
  private readonly router = inject(Router);
  readonly registering = this.router.url.startsWith('/cadastro');
  readonly model = signal({ login: '', password: '', factor: '' });
  readonly fields = form(this.model, (path) => {
    required(path.login);
    email(path.login);
    maxLength(path.login, 160);
    required(path.password);
    maxLength(path.password, 128);
    if (this.registering) minLength(path.password, 12);
    maxLength(path.factor, 22);
  });
  readonly busy = signal(false);
  readonly error = signal('');
  readonly success = signal('');
  readonly showPassword = signal(false);
  readonly title = computed(() =>
    this.registering ? 'Sua jornada começa aqui.' : 'Bom ter você por aqui.',
  );

  async send(event: Event) {
    event.preventDefault();
    if (this.busy()) return;
    this.fields.login().markAsTouched();
    this.fields.password().markAsTouched();
    this.fields.factor().markAsTouched();
    if (this.fields().invalid()) return;
    this.busy.set(true);
    this.error.set('');
    this.success.set('');
    const { login, password, factor } = this.model();
    try {
      if (this.registering) {
        await this.session.register(login, password);
        this.success.set('Cadastro realizado. Entre para abrir sua conta.');
      } else {
        await this.session.login(login, password, factor);
        await this.router.navigateByUrl('/conta');
      }
      this.model.update((value) => ({ ...value, password: '', factor: '' }));
    } catch (error) {
      this.error.set(apiError(error));
    } finally {
      this.busy.set(false);
    }
  }
}
