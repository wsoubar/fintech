import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from './app.routes';
import { App } from './app';

describe('Navegação pública', () => {
  beforeEach(() =>
    TestBed.configureTestingModule({
      providers: [provideRouter(routes), provideHttpClient()],
    }),
  );
  it('redireciona uma rota protegida sem sessão para o login', async () => {
    const harness = await RouterTestingHarness.create('/conta');
    expect(harness.routeNativeElement?.textContent).toContain('Bom ter você por aqui.');
  });
  it('troca cadastro por login com validação e títulos correspondentes', async () => {
    const harness = await RouterTestingHarness.create('/cadastro');
    expect(harness.routeNativeElement?.textContent).toContain('Sua jornada começa aqui.');
    await harness.navigateByUrl('/entrar');
    expect(harness.routeNativeElement?.textContent).toContain('Bom ter você por aqui.');
  });
  it('alterna o tema e expõe a indicação de valores fictícios', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const element: HTMLElement = fixture.nativeElement;
    element.querySelector<HTMLButtonElement>('.theme-button')!.click();
    await fixture.whenStable();
    expect(element.querySelector('.app')?.classList.contains('dark')).toBe(true);
    expect(element.textContent).toContain('Valores fictícios.');
  });
});
