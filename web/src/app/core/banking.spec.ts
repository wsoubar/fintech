import { TestBed } from '@angular/core/testing';
import { provideHttpClient, HttpErrorResponse } from '@angular/common/http';
import { Router, provideRouter } from '@angular/router';
import { vi } from 'vitest';
import { Banking, dueInstant } from './banking';
import { Session } from './session';
import { Accounts } from './accounts';
import { Transactions } from './transactions';
import { Schedules } from '../features/schedules/schedules';
import { Limits } from '../features/limits/limits';
import { Security } from '../features/security/security';
import { managerGuard, auditorGuard, clientGuard } from '../app.routes';
import { Management } from '../features/management/management';
const key = '11111111-1111-4111-8111-111111111111';
describe('Novas jornadas bancárias', () => {
  let api: Banking;
  let role: string;
  let logout: ReturnType<typeof vi.fn>;
  beforeEach(() => {
    role = 'CLIENTE';
    logout = vi.fn().mockResolvedValue(undefined);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideRouter([]),
        { provide: Session, useValue: { role: () => role, authenticated: () => true, logout } },
        { provide: Accounts, useValue: { me: vi.fn().mockResolvedValue({ id: 'origem' }) } },
        {
          provide: Transactions,
          useValue: {
            resolve: vi.fn().mockResolvedValue({ key, accountId: 'destino' }),
            receipt: vi
              .fn()
              .mockResolvedValue({ kind: 'DEPOSIT', amount: '10.00', accountId: 'conta' }),
          },
        },
      ],
    });
    api = TestBed.inject(Banking);
    vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    vi.spyOn(api, 'schedules').mockResolvedValue([]);
    vi.spyOn(api, 'limits').mockResolvedValue([]);
  });
  it('guards respeitam os papéis cliente, gerente e auditor', () => {
    const check = (guard: typeof managerGuard) =>
      TestBed.runInInjectionContext(() => guard({} as never, {} as never));
    expect(check(managerGuard)).not.toBe(true);
    expect(check(clientGuard)).toBe(true);
    role = 'GERENTE';
    expect(check(managerGuard)).toBe(true);
    expect(check(auditorGuard)).not.toBe(true);
    role = 'AUDITOR';
    expect(check(auditorGuard)).toBe(true);
    expect(check(managerGuard)).not.toBe(true);
    expect(check(clientGuard)).not.toBe(true);
  });
  it('converte offset sem depender do fuso do navegador e rejeita datas impossíveis', () => {
    expect(dueInstant('2030-01-15T10:30', '-03:00')).toBe('2030-01-15T13:30:00.000Z');
    expect(dueInstant('2030-01-15T10:30', '+05:30')).toBe('2030-01-15T05:00:00.000Z');
    expect(dueInstant('2030-02-30T10:30', '-03:00')).toBeNull();
    expect(dueInstant('2030-01-01T10:30', '+14:30')).toBeNull();
  });
  it('bloqueia novo agendamento após resposta perdida inclusive ao navegar', async () => {
    const f = TestBed.createComponent(Schedules);
    await f.whenStable();
    const p = f.componentInstance;
    p.model.set({
      key,
      amount: '12,50',
      description: 'Futuro',
      local: '2030-01-15T10:30',
      offset: '-03:00',
    });
    await p.prepare();
    const post = vi.spyOn(api, 'post').mockRejectedValue(new HttpErrorResponse({ status: 0 }));
    await p.create();
    await p.create();
    expect(post).toHaveBeenCalledTimes(1);
    expect(post.mock.calls[0][1]).toMatchObject({
      amount: '12.50',
      dueAt: '2030-01-15T13:30:00.000Z',
    });
    f.destroy();
    const next = TestBed.createComponent(Schedules);
    await next.whenStable();
    expect(next.componentInstance.api.scheduleUncertain()).toBe(true);
  });
  it('trata conflito de cancelamento sem marcar como cancelado', async () => {
    const f = TestBed.createComponent(Schedules);
    await f.whenStable();
    const p = f.componentInstance;
    p.selected.set({ id: key, status: 'REVIEW' } as never);
    vi.spyOn(api, 'cancel').mockRejectedValue(
      new HttpErrorResponse({ status: 409, error: { detail: 'Execução já decidida' } }),
    );
    await p.cancel(key);
    expect(p.selected()?.status).toBe('REVIEW');
    expect(p.error()).toContain('Execução já decidida');
  });
  it('auditor não envia solicitação nem decisão de limites', async () => {
    role = 'AUDITOR';
    const f = TestBed.createComponent(Limits);
    await f.whenStable();
    const p = f.componentInstance;
    const post = vi.spyOn(api, 'post');
    p.model.set({ perOperation: '1000', daily: '2000' });
    p.selected.set({ id: key, status: 'PENDING' } as never);
    p.reason.set({ reason: 'Teste' });
    await p.create();
    await p.decide(true);
    expect(post).not.toHaveBeenCalled();
    expect(api.limits).toHaveBeenCalledWith(true);
  });
  it('decisão exige motivo e nova consulta depois de resultado incerto', async () => {
    role = 'GERENTE';
    const f = TestBed.createComponent(Limits);
    await f.whenStable();
    const p = f.componentInstance;
    const post = vi.spyOn(api, 'post').mockRejectedValue(new HttpErrorResponse({ status: 0 }));
    p.selected.set({ id: key } as never);
    await p.decide(true);
    expect(post).not.toHaveBeenCalled();
    p.reason.set({ reason: 'Analisado' });
    await p.decide(true);
    expect(api.limitDecisionBlocked()).toBe(true);
    await p.load();
    expect(api.limitDecisionBlocked()).toBe(false);
  });
  it('TOTP limpa senha, mostra códigos uma vez e exige nova autenticação', async () => {
    const p = TestBed.createComponent(Security).componentInstance;
    vi.spyOn(api, 'post')
      .mockResolvedValueOnce({ secret: 'TESTE', uri: 'otpauth://teste' })
      .mockResolvedValueOnce({ recoveryCodes: ['recuperacao'] });
    p.model.set({ password: 'SenhaTeste123!', factor: '' });
    await p.start();
    expect(p.model().password).toBe('');
    p.confirmModel.set({ code: '123456' });
    await p.confirm();
    expect(p.setup()).toBeNull();
    expect(p.codes()).toEqual(['recuperacao']);
    expect(p.canLeave()).toBe(false);
    await p.finish();
    expect(p.codes()).toEqual([]);
    expect(logout).toHaveBeenCalledOnce();
  });
  it('TOTP não repete confirmação após resposta perdida', async () => {
    const p = TestBed.createComponent(Security).componentInstance;
    p.setup.set({ secret: 'TESTE', uri: 'otpauth://teste' });
    p.confirmModel.set({ code: '123456' });
    const post = vi.spyOn(api, 'post').mockRejectedValue(new HttpErrorResponse({ status: 0 }));
    await p.confirm();
    await p.confirm();
    expect(post).toHaveBeenCalledTimes(1);
    expect(p.lost()).toBe(true);
    expect(p.setup()).toBeNull();
  });
  it('depósito e estorno preservam chave e corpo no reenvio', async () => {
    role = 'GERENTE';
    vi.spyOn(api, 'get').mockResolvedValue({ id: key });
    const p = TestBed.createComponent(Management).componentInstance;
    p.model.set({ type: 'deposit', id: key, amount: '10,20', reason: 'Crédito de teste' });
    await p.review();
    const original = api.managerIntent()!;
    const send = vi
      .spyOn(api, 'managerSend')
      .mockRejectedValueOnce(new HttpErrorResponse({ status: 0 }))
      .mockResolvedValueOnce({ id: 'op', kind: 'DEPOSIT', amount: '10.20' } as never);
    await p.confirm();
    p.edit();
    expect(api.managerIntent()?.key).toBe(original.key);
    expect(api.managerIntent()?.uncertain).toBe(true);
    await p.confirm();
    expect(send.mock.calls[1][0].body).toEqual(original.body);
    expect(send.mock.calls[1][0].key).toBe(original.key);
    p.model.set({ type: 'reversal', id: key, amount: '', reason: 'Correção integral' });
    await p.review();
    expect(api.managerIntent()?.path).toBe('/admin/deposits/' + key + '/reversal');
    expect(api.managerIntent()?.body).toEqual({ reason: 'Correção integral' });
  });
});
