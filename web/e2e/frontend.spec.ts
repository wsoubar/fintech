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

test('extrato, comprovante e Pix idempotente em análise', async ({ page }, info) => {
  const key = '22222222-2222-4222-8222-222222222222';
  const operation = '33333333-3333-4333-8333-333333333333';
  const attempts: { key: string; body: unknown }[] = [];
  const receipt = {
    id: 'caso',
    status: 'AWAITING_REVIEW',
    sourceAccountId: 'origem',
    destinationAccountId: 'destino',
    destinationKey: key,
    amount: '12.50',
    description: 'Teste',
    createdAt: '2026-11-12T12:00:00Z',
  };
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.route('**/api/v1/**', async (route) => {
    const url = new URL(route.request().url()),
      path = url.pathname;
    if (path.endsWith('/auth/login'))
      return route.fulfill({
        json: { accessToken: jwt, refreshToken: 'refresh', expiresInSeconds: 600 },
      });
    expect(route.request().headers()['authorization']).toBe(`Bearer ${jwt}`);
    if (path.endsWith('/accounts/me'))
      return route.fulfill({ json: { id: 'origem', status: 'ACTIVE' } });
    if (path.endsWith('/balance'))
      return route.fulfill({ json: { amount: '100.00', reserved: '0.00', available: '100.00' } });
    if (path.endsWith('/statement'))
      return route.fulfill({
        json:
          url.searchParams.get('page') === '0'
            ? Array.from({ length: 20 }, (_, i) => ({
                operationId: operation,
                kind: i % 2 ? 'TRANSFER' : 'DEPOSIT',
                side: i % 2 ? 'DEBIT' : 'CREDIT',
                amount: '12.50',
                createdAt: receipt.createdAt,
              }))
            : [],
      });
    if (path.includes('/operations/'))
      return route.fulfill({
        json: {
          id: operation,
          kind: 'DEPOSIT',
          accountId: 'origem',
          amount: '12.50',
          createdAt: receipt.createdAt,
        },
      });
    if (path.endsWith('/pix-keys/me')) return route.fulfill({ json: [] });
    if (path.endsWith('/pix-keys'))
      return route.fulfill({ json: { key, accountId: 'origem', createdAt: receipt.createdAt } });
    if (path.includes('/pix-keys/'))
      return route.fulfill({ json: { key, accountId: 'destino', createdAt: receipt.createdAt } });
    if (path.endsWith('/transfers')) {
      attempts.push({
        key: route.request().headers()['idempotency-key'],
        body: route.request().postDataJSON(),
      });
      if (attempts.length === 1) return route.abort('failed');
      return route.fulfill({ status: 201, json: receipt });
    }
    if (path.endsWith('/transfers/caso'))
      return route.fulfill({ json: { ...receipt, id: operation, status: 'COMPLETED' } });
    throw new Error(path);
  });
  await page.goto('/entrar');
  await page.getByLabel('E-mail', { exact: true }).fill('cliente@example.com');
  await page.getByLabel('Senha', { exact: true }).fill('senha-ficticia-123');
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await page.getByRole('link', { name: 'Extrato', exact: true }).click();
  await expect(page.locator('.movement')).toHaveCount(20);
  await page.getByRole('combobox', { name: 'Movimento', exact: true }).selectOption('DEBIT');
  await expect(page.locator('.movement')).toHaveCount(10);
  await page.getByRole('button', { name: 'Ver comprovante' }).first().click();
  await expect(page.getByRole('region', { name: 'Comprovante', exact: true })).toContainText(
    operation,
  );
  await page.getByRole('button', { name: 'Próxima', exact: true }).click();
  await expect(page.getByText('Página 2', { exact: true })).toBeVisible();
  await expect(page.locator('.movement')).toHaveCount(0);
  await page.getByRole('link', { name: 'Pix interno', exact: true }).click();
  await page.getByRole('button', { name: 'Criar chave', exact: true }).click();
  await expect(page.locator('.key')).toContainText(key);
  await page.getByLabel('Chave aleatória do destinatário').fill(key);
  await page.getByLabel('Valor em reais').fill('12,50');
  await page.getByLabel('Descrição (opcional)').fill('Teste');
  await page.getByRole('button', { name: 'Consultar e revisar' }).click();
  await expect(page.getByText('Revise a transferência')).toBeVisible();
  await page.getByRole('button', { name: 'Confirmar transferência' }).click();
  await expect(page.getByRole('button', { name: 'Reenviar mesma transferência' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Editar', exact: true })).toBeDisabled();
  await page.getByRole('link', { name: 'Extrato', exact: true }).click();
  await page.getByRole('link', { name: 'Pix interno', exact: true }).click();
  await page.getByRole('button', { name: 'Reenviar mesma transferência' }).click();
  expect(attempts).toHaveLength(2);
  expect(attempts[0]).toEqual(attempts[1]);
  expect(attempts[0].body).toEqual({ destinationKey: key, amount: '12.50', description: 'Teste' });
  await expect(page.getByRole('region', { name: 'Resultado da transferência' })).toContainText(
    'Saldo reservado',
  );
  await page.getByRole('button', { name: 'Atualizar situação' }).click();
  await expect(page.getByRole('region', { name: 'Resultado da transferência' })).toContainText(
    'Concluída',
  );
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: info.outputPath('pix-concluido.png'), fullPage: true });
  expect(errors).toEqual([]);
});
