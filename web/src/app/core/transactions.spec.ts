import { decimal, money } from './transactions';
describe('Valores monetários', () => {
  it('normaliza sem ponto flutuante e rejeita formatos ambíguos', () => {
    expect(decimal('9007199254740993,01')).toBe('9007199254740993.01');
    expect(decimal('00012,5')).toBe('12.50');
    for (const v of ['0', '-1', '1.234,56', '1e3', '1.001', '100000000000000000', 'NaN'])
      expect(decimal(v)).toBeNull();
    expect(money('9007199254740993.01')).toBe('R$ 9.007.199.254.740.993,01');
  });
});
