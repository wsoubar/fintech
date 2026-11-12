import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { Account } from './account';
import { Accounts } from '../../core/accounts';
import { Session } from '../../core/session';

describe('Conta', () => {
  const existing = { id: 'conta-existente', status: 'ACTIVE' };
  let api: {
    me: ReturnType<typeof vi.fn>;
    open: ReturnType<typeof vi.fn>;
    balance: ReturnType<typeof vi.fn>;
  };
  beforeEach(() => {
    api = {
      me: vi.fn().mockResolvedValue(existing),
      open: vi.fn(),
      balance: vi
        .fn()
        .mockResolvedValue({ amount: '100.00', reserved: '30.00', available: '70.00' }),
    };
    TestBed.configureTestingModule({
      providers: [
        { provide: Accounts, useValue: api },
        { provide: Session, useValue: { role: () => 'CLIENTE' } },
      ],
    });
  });
  it('reconcilia resposta perdida na abertura sem enviar outra criação', async () => {
    api.me.mockRejectedValueOnce(new HttpErrorResponse({ status: 404 }));
    const fixture = TestBed.createComponent(Account);
    await fixture.whenStable();
    expect(fixture.componentInstance.missing()).toBe(true);
    api.open.mockRejectedValue(new HttpErrorResponse({ status: 0 }));
    await fixture.componentInstance.open();
    expect(api.open).toHaveBeenCalledTimes(1);
    expect(fixture.componentInstance.account()?.id).toBe('conta-existente');
    expect(fixture.componentInstance.missing()).toBe(false);
  });
  it('apresenta saldos separados e formata valores grandes sem arredondamento', async () => {
    const fixture = TestBed.createComponent(Account);
    await fixture.whenStable();
    const content = (fixture.nativeElement as HTMLElement).textContent;
    expect(content).toContain('R$ 70,00');
    expect(content).toContain('R$ 100,00');
    expect(content).toContain('R$ 30,00');
    expect(fixture.componentInstance.money('9007199254740993.01')).toBe(
      'R$ 9.007.199.254.740.993,01',
    );
  });
});
