import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Session, Tokens } from './session';
import { authInterceptor } from './auth-interceptor';

function tokens(label: string): Tokens {
  return {
    accessToken: `header.${btoa(JSON.stringify({ role: 'CLIENTE', label }))}.signature`,
    refreshToken: label,
    expiresInSeconds: 600,
  };
}
describe('Sessão e interceptor HTTP', () => {
  let session: Session;
  let http: HttpClient;
  let backend: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    session = TestBed.inject(Session);
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
  });
  afterEach(() => backend.verify());
  async function login() {
    const request = session.login('cliente@example.com', 'senha-de-teste', '123456');
    backend.expectOne('/api/v1/auth/login').flush(tokens('original'));
    await request;
  }
  it('envia o fator, mantém o papel em memória e não expõe credenciais a URLs externas', async () => {
    const promise = session.login('cliente@example.com', 'senha-de-teste', '123456');
    const request = backend.expectOne('/api/v1/auth/login');
    expect(request.request.body.factor).toBe('123456');
    expect(request.request.headers.has('Authorization')).toBe(false);
    request.flush(tokens('original'));
    await promise;
    expect(session.role()).toBe('CLIENTE');
    const external = firstValueFrom(http.get('https://example.com/data'));
    const externalRequest = backend.expectOne('https://example.com/data');
    expect(externalRequest.request.headers.has('Authorization')).toBe(false);
    externalRequest.flush({});
    await external;
  });
  it('compartilha uma rotação entre respostas 401 concorrentes', async () => {
    await login();
    const a = firstValueFrom(http.get('/api/v1/accounts/me'));
    const b = firstValueFrom(http.get('/api/v1/accounts/me/balance'));
    backend.expectOne('/api/v1/accounts/me').flush({}, { status: 401, statusText: 'Unauthorized' });
    backend
      .expectOne('/api/v1/accounts/me/balance')
      .flush({}, { status: 401, statusText: 'Unauthorized' });
    const refresh = backend.expectOne('/api/v1/auth/refresh');
    expect(refresh.request.body.refreshToken).toBe('original');
    refresh.flush(tokens('rotated'));
    await new Promise((resolve) => setTimeout(resolve, 0));
    const requests = backend.match((request) => request.url.startsWith('/api/v1/accounts/'));
    expect(requests.length).toBe(2);
    for (const request of requests) {
      expect(request.request.headers.get('Authorization')).toBe(
        `Bearer ${tokens('rotated').accessToken}`,
      );
      request.flush({});
    }
    await Promise.all([a, b]);
  });
  it('encerra a sessão após falha de refresh', async () => {
    await login();
    const refresh = session.refresh(session.accessToken()!);
    const assertion = expect(refresh).rejects.toBeDefined();
    backend
      .expectOne('/api/v1/auth/refresh')
      .flush({}, { status: 401, statusText: 'Unauthorized' });
    await assertion;
    expect(session.authenticated()).toBe(false);
    expect(session.notice()).toContain('expirou');
  });
  it('não repete uma escrita após erro de rede', async () => {
    await login();
    const request = firstValueFrom(http.post('/api/v1/accounts', {}));
    const assertion = expect(request).rejects.toBeDefined();
    backend.expectOne('/api/v1/accounts').error(new ProgressEvent('error'));
    await assertion;
    backend.expectNone('/api/v1/accounts');
    backend.expectNone('/api/v1/auth/refresh');
  });
  it('não restaura sessão encerrada se o refresh chega atrasado', async () => {
    await login();
    const refresh = session.refresh(session.accessToken()!);
    const assertion = expect(refresh).rejects.toBeDefined();
    session.expire();
    backend.expectOne('/api/v1/auth/refresh').flush(tokens('late'));
    await assertion;
    expect(session.authenticated()).toBe(false);
  });
  it('revoga o refresh no logout e limpa a sessão local', async () => {
    await login();
    const logout = session.logout();
    await new Promise((resolve) => setTimeout(resolve, 0));
    const request = backend.expectOne('/api/v1/auth/logout');
    expect(request.request.body.refreshToken).toBe('original');
    expect(session.authenticated()).toBe(false);
    request.flush(null);
    await logout;
  });
});
