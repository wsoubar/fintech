import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { signal } from '@angular/core';
import { Pix } from './pix';
import { Transactions } from '../../core/transactions';
import { Accounts } from '../../core/accounts';
import { Session } from '../../core/session';
describe('Pix interno', () => {
  const key = '22222222-2222-4222-8222-222222222222';
  let api: {
    intent: ReturnType<typeof signal<any>>;
    result: ReturnType<typeof signal<any>>;
    sending: ReturnType<typeof signal<boolean>>;
    keys: ReturnType<typeof vi.fn>;
    resolve: ReturnType<typeof vi.fn>;
    transfer: ReturnType<typeof vi.fn>;
    transferReceipt: ReturnType<typeof vi.fn>;
  };
  beforeEach(() => {
    api = {
      intent: signal(null),
      result: signal(null),
      sending: signal(false),
      keys: vi.fn().mockResolvedValue([]),
      resolve: vi.fn().mockResolvedValue({ key, accountId: 'destino' }),
      transfer: vi.fn(),
      transferReceipt: vi.fn(),
    };
    TestBed.configureTestingModule({
      providers: [
        { provide: Transactions, useValue: api },
        { provide: Accounts, useValue: { me: vi.fn().mockResolvedValue({ id: 'origem' }) } },
        { provide: Session, useValue: { authenticated: () => true } },
      ],
    });
  });
  async function reviewed() {
    const f = TestBed.createComponent(Pix);
    await f.whenStable();
    f.componentInstance.model.set({ key, amount: '12,50', description: 'Teste' });
    await f.componentInstance.review();
    return f.componentInstance;
  }
  it('reenvia o mesmo corpo e chave após resposta perdida sem permitir edição', async () => {
    const p = await reviewed();
    const original = api.intent();
    api.transfer
      .mockRejectedValueOnce(new HttpErrorResponse({ status: 0 }))
      .mockResolvedValueOnce({ id: 'caso', status: 'AWAITING_REVIEW', amount: '12.50' });
    await p.confirm();
    p.edit();
    expect(api.intent().key).toBe(original.key);
    expect(api.intent().uncertain).toBe(true);
    await p.confirm();
    expect(api.transfer.mock.calls[0][0].body).toEqual(api.transfer.mock.calls[1][0].body);
    expect(api.transfer.mock.calls[0][0].key).toBe(api.transfer.mock.calls[1][0].key);
    expect(p.result()?.status).toBe('AWAITING_REVIEW');
    expect(api.intent()).toBeNull();
  });
  it('impede duplo envio em andamento', async () => {
    const p = await reviewed();
    let finish!: (v: unknown) => void;
    api.transfer.mockImplementation(() => new Promise((resolve) => (finish = resolve)));
    const pending = p.confirm();
    await p.confirm();
    p.edit();
    expect(api.transfer).toHaveBeenCalledTimes(1);
    expect(api.intent()).not.toBeNull();
    finish({ id: 'op', status: 'COMPLETED' });
    await pending;
  });
  it('atualiza o id do caso para a operação após aprovação', async () => {
    const p = await reviewed();
    api.result.set({ id: 'caso', status: 'AWAITING_REVIEW' });
    api.transferReceipt.mockResolvedValue({ id: 'operacao', status: 'COMPLETED' });
    await p.refreshResult();
    expect(api.transferReceipt).toHaveBeenCalledWith('caso');
    expect(p.result()?.id).toBe('operacao');
  });
  it('impede transferência para a própria conta', async () => {
    api.resolve.mockResolvedValue({ key, accountId: 'origem' });
    const p = await reviewed();
    expect(api.intent()).toBeNull();
    expect(p.error()).toContain('diferente');
  });
});
