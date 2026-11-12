import { expect, test } from '@playwright/test';

const jwt = `header.${Buffer.from(JSON.stringify({ role: 'CLIENTE' })).toString('base64url')}.signature`;

test('cadastro, login, abertura, saldo e logout com API simulada', async ({ page }, testInfo) => {
  let accountOpen = false;
  let opens = 0;
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    if (path.endsWith('/auth/register')) {
      expect(route.request().postDataJSON()).toMatchObject({ login: 'cliente@example.com' });
      return route.fulfill({ status: 201, json: { id: 'usuario-teste' } });
    }
    if (path.endsWith('/auth/login')) {
      expect(route.request().postDataJSON().factor).toBe('123456');
      return route.fulfill({
        json: { accessToken: jwt, refreshToken: 'test-refresh', expiresInSeconds: 600 },
      });
    }
    expect(route.request().headers()['authorization']).toBe(`Bearer ${jwt}`);
    if (path.endsWith('/auth/logout')) return route.fulfill({ status: 204 });
    if (path.endsWith('/accounts') && method === 'POST') {
      opens++;
      accountOpen = true;
      return route.fulfill({ status: 201, json: { id: 'conta-teste', status: 'ACTIVE' } });
    }
    if (path.endsWith('/accounts/me'))
      return route.fulfill({
        status: accountOpen ? 200 : 404,
        json: accountOpen
          ? { id: 'conta-teste', status: 'ACTIVE' }
          : { detail: 'Conta não encontrada' },
      });
    if (path.endsWith('/balance'))
      return route.fulfill({
        json: { accountId: 'conta-teste', amount: '100.00', reserved: '30.00', available: '70.00' },
      });
    throw new Error(`Endpoint inesperado: ${path}`);
  });
  await page.goto('/conta');
  await expect(page).toHaveURL(/entrar/);
  await page.screenshot({ path: testInfo.outputPath('login-claro.png'), fullPage: true });
  await page.getByRole('link', { name: 'Criar meu acesso', exact: true }).click();
  await page.getByLabel('E-mail', { exact: true }).fill('cliente@example.com');
  await page.getByLabel('Senha', { exact: true }).fill('senha-ficticia-123');
  await page.getByRole('button', { name: 'Criar meu acesso' }).click();
  await expect(page.getByRole('status')).toContainText('Cadastro realizado');
  await page.getByRole('link', { name: 'Entrar na conta' }).click();
  await page.getByLabel('E-mail', { exact: true }).fill('cliente@example.com');
  await page.getByLabel('Senha', { exact: true }).fill('senha-ficticia-123');
  await page.getByRole('button', { name: 'Mostrar senha' }).click();
  await expect(page.getByLabel('Senha', { exact: true })).toHaveAttribute('type', 'text');
  await page.getByLabel('Código de autenticação').fill('123456');
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await page.getByRole('button', { name: 'Abrir minha conta' }).click();
  await expect(page.locator('.balance')).toContainText('R$ 70,00');
  expect(opens).toBe(1);
  await page.getByRole('button', { name: 'Ocultar valores' }).click();
  await expect(page.locator('.balance')).toContainText('••••••');
  await page.getByRole('button', { name: 'Alternar tema escuro' }).click();
  await expect(page.locator('.app')).toHaveClass(/dark/);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  expect(
    await page.evaluate(
      () => Object.keys(localStorage).length + Object.keys(sessionStorage).length,
    ),
  ).toBe(0);
  await page.screenshot({ path: testInfo.outputPath('conta-escuro.png'), fullPage: true });
  await page.getByRole('button', { name: 'Sair', exact: true }).click();
  await expect(page).toHaveURL(/entrar/);
  expect(errors).toEqual([]);
});

test('exibe validação e erro de conexão sem autenticar', async ({ page }) => {
  await page.route('**/api/v1/auth/login', (route) => route.abort('failed'));
  await page.goto('/entrar');
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await expect(page.getByText('Informe um e-mail válido')).toBeVisible();
  await page.getByLabel('E-mail', { exact: true }).fill('cliente@example.com');
  await page.getByLabel('Senha', { exact: true }).fill('senha-ficticia-123');
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await expect(page.getByRole('alert')).toContainText('Não foi possível conectar');
  await expect(page).toHaveURL(/entrar/);
});
