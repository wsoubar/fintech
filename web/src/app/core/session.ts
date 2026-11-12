import { HttpBackend, HttpClient, HttpErrorResponse } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

export interface Tokens {
  accessToken: string;
  refreshToken: string;
  expiresInSeconds: number;
}
export type Role = 'CLIENTE' | 'GERENTE' | 'AUDITOR';

@Injectable({ providedIn: 'root' })
export class Session {
  // Auth requests bypass the interceptor so refresh never recursively refreshes itself.
  private readonly http = new HttpClient(inject(HttpBackend));
  private readonly tokens = signal<Tokens | null>(null);
  private generation = 0;
  private refreshing?: Promise<string>;
  readonly accessToken = computed(() => this.tokens()?.accessToken ?? null);
  readonly authenticated = computed(() => !!this.tokens());
  readonly notice = signal('');
  readonly role = computed<Role | null>(() => {
    try {
      const payload = this.accessToken()!.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
      const role: unknown = JSON.parse(atob(payload)).role;
      return role === 'CLIENTE' || role === 'GERENTE' || role === 'AUDITOR' ? role : null;
    } catch {
      return null;
    }
  });

  register(login: string, password: string) {
    return firstValueFrom(
      this.http.post<{ id: string }>('/api/v1/auth/register', { login, password }),
    );
  }

  async login(login: string, password: string, factor: string) {
    const generation = ++this.generation;
    const tokens = await firstValueFrom(
      this.http.post<Tokens>('/api/v1/auth/login', {
        login,
        password,
        ...(factor ? { factor } : {}),
      }),
    );
    if (generation === this.generation) {
      this.tokens.set(tokens);
      this.notice.set('');
    }
  }

  refresh(failedToken: string): Promise<string> {
    if (!this.tokens()) return Promise.reject(new Error('Sessão encerrada'));
    if (this.accessToken() !== failedToken) return Promise.resolve(this.accessToken()!);
    if (this.refreshing) return this.refreshing;
    const generation = this.generation;
    const refreshToken = this.tokens()!.refreshToken;
    const request = firstValueFrom(
      this.http.post<Tokens>('/api/v1/auth/refresh', { refreshToken }, { timeout: 10000 }),
    )
      .then((tokens) => {
        if (generation !== this.generation) throw new Error('Sessão encerrada');
        this.tokens.set(tokens);
        return tokens.accessToken;
      })
      .catch((error) => {
        if (generation === this.generation) this.expire();
        throw error;
      })
      .finally(() => {
        if (this.refreshing === request) this.refreshing = undefined;
      });
    this.refreshing = request;
    return request;
  }

  expire() {
    ++this.generation;
    this.tokens.set(null);
    this.refreshing = undefined;
    this.notice.set('Sua sessão expirou. Entre novamente para continuar.');
  }

  async logout() {
    // Complete pending rotation before revoking its current refresh token.
    try {
      await this.refreshing;
    } catch {
      /* Session is already expired. */
    }
    const tokens = this.tokens();
    ++this.generation;
    this.tokens.set(null);
    this.notice.set('');
    if (!tokens) return;
    try {
      await firstValueFrom(
        this.http.post(
          '/api/v1/auth/logout',
          { refreshToken: tokens.refreshToken },
          {
            headers: { Authorization: `Bearer ${tokens.accessToken}` },
            timeout: 10000,
          },
        ),
      );
    } catch {
      this.notice.set(
        'Você saiu deste navegador. Não foi possível confirmar a revogação no servidor.',
      );
    }
  }
}

export function apiError(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    if (error.status === 0)
      return 'Não foi possível conectar ao servidor. Verifique a conexão e tente novamente.';
    if (error.status === 401)
      return 'Credenciais ou fator de autenticação inválidos, ou sessão expirada.';
    if (error.status === 403) return 'Seu perfil não tem permissão para esta ação.';
    if (error.status === 429) return 'Muitas tentativas. Aguarde antes de tentar novamente.';
    if (typeof error.error?.detail === 'string') return error.error.detail;
  }
  return 'Não foi possível concluir a solicitação. Tente novamente.';
}
