import { TestBed } from '@angular/core/testing';
import { Statement } from './statement';
import { Transactions } from '../../core/transactions';
describe('Extrato', () => {
  it('pagina, filtra a página e mantém resultados anteriores em falha', async () => {
    const api = {
      statement: vi.fn().mockResolvedValue([
        {
          operationId: 'op',
          side: 'CREDIT',
          kind: 'DEPOSIT',
          amount: '10.00',
          createdAt: '2026-11-12T10:00:00Z',
        },
      ]),
      receipt: vi.fn().mockResolvedValue({ id: 'op' }),
    };
    TestBed.configureTestingModule({ providers: [{ provide: Transactions, useValue: api }] });
    const f = TestBed.createComponent(Statement);
    await f.whenStable();
    const s = f.componentInstance;
    s.filters.set({ side: 'DEBIT', kind: '' });
    expect(s.visible()).toEqual([]);
    s.filters.set({ side: 'CREDIT', kind: '' });
    expect(s.visible()).toHaveLength(1);
    await s.load(1);
    expect(api.statement).toHaveBeenLastCalledWith(1);
    api.statement.mockRejectedValue(new Error('falha'));
    await s.load(2);
    expect(s.page()).toBe(1);
    await s.showReceipt('op');
    expect(api.receipt).toHaveBeenCalledWith('op');
    expect(s.receipt()?.id).toBe('op');
  });
});
