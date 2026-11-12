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
  await expect(page.locator('.field-error')).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: info.outputPath('pix-concluido.png'), fullPage: true });
  expect(errors).toEqual([]);
});

const ids = {
  account: '11111111-1111-4111-8111-111111111111',
  key: '22222222-2222-4222-8222-222222222222',
  schedule: '33333333-3333-4333-8333-333333333333',
  request: '44444444-4444-4444-8444-444444444444',
  operation: '55555555-5555-4555-8555-555555555555',
  fraud: '66666666-6666-4666-8666-666666666666',
};
async function signInRole(page: import('@playwright/test').Page, role: string) {
  const token = `header.${Buffer.from(JSON.stringify({ role })).toString('base64url')}.signature`;
  await page.route('**/api/v1/auth/login', (r) =>
    r.fulfill({ json: { accessToken: token, refreshToken: 'fixture', expiresInSeconds: 600 } }),
  );
  await page.goto('/entrar');
  await page.getByLabel('E-mail').fill('fixture@example.com');
  await page.getByLabel('Senha', { exact: true }).fill('SenhaForte123!');
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await expect(page.getByRole('heading', { name: 'Visão geral' })).toBeVisible();
}
async function noOverflow(page: import('@playwright/test').Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(
    true,
  );
}

test('agendamento, limite e ativação TOTP com guarda dos códigos', async ({ page }, info) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  let schedule: any = null;
  let requests: any[] = [];
  await page.route('**/api/v1/**', async (r) => {
    const path = new URL(r.request().url()).pathname,
      method = r.request().method();
    if (path.endsWith('/accounts/me'))
      return r.fulfill({ json: { id: ids.account, status: 'ACTIVE' } });
    if (path.endsWith('/balance'))
      return r.fulfill({
        json: { accountId: ids.account, amount: '100', reserved: '0', available: '100' },
      });
    if (path.endsWith('/pix-keys/' + ids.key))
      return r.fulfill({
        json: { key: ids.key, accountId: 'destino', createdAt: '2026-11-12T12:00:00Z' },
      });
    if (path.endsWith('/schedules') && method === 'GET')
      return r.fulfill({ json: schedule ? [schedule] : [] });
    if (path.endsWith('/schedules') && method === 'POST') {
      const body = r.request().postDataJSON();
      expect(body.dueAt).toBe('2030-01-15T13:30:00.000Z');
      expect(body.amount).toBe('12.50');
      expect(r.request().headers()['idempotency-key']).toBeUndefined();
      schedule = {
        ...body,
        id: ids.schedule,
        status: 'PENDING',
        operationId: null,
        fraudCaseId: null,
        failure: null,
      };
      return r.fulfill({ status: 201, json: schedule });
    }
    if (path.endsWith('/schedules/' + ids.schedule + '/cancel')) {
      schedule.status = 'CANCELLED';
      return r.fulfill({ json: schedule });
    }
    if (path.endsWith('/schedules/' + ids.schedule)) return r.fulfill({ json: schedule });
    if (path.endsWith('/limit-requests') && method === 'GET') return r.fulfill({ json: requests });
    if (path.endsWith('/limit-requests') && method === 'POST') {
      expect(r.request().postDataJSON()).toEqual({ perOperation: '6000.00', daily: '15000.00' });
      requests = [
        {
          id: ids.request,
          accountId: ids.account,
          ...r.request().postDataJSON(),
          status: 'PENDING',
          createdAt: '2026-11-12T12:00:00Z',
        },
      ];
      return r.fulfill({ status: 201, json: requests[0] });
    }
    if (path.endsWith('/totp/start')) {
      expect(r.request().postDataJSON().password).toBe('SenhaForte123!');
      return r.fulfill({
        json: { secret: 'JBSWY3DPEHPK3PXP', uri: 'otpauth://totp/fixture?secret=JBSWY3DPEHPK3PXP' },
      });
    }
    if (path.endsWith('/totp/confirm'))
      return r.fulfill({ json: { recoveryCodes: ['fixture-code-1', 'fixture-code-2'] } });
    if (path.endsWith('/auth/logout')) return r.fulfill({ status: 204 });
    return r.fulfill({ status: 404, json: { detail: 'Rota inesperada ' + path } });
  });
  await signInRole(page, 'CLIENTE');
  await page.getByRole('link', { name: 'Agendamentos', exact: true }).click();
  await page.getByLabel('Chave de destino', { exact: true }).fill(ids.key);
  await page.getByLabel('Valor em reais').fill('12,50');
  await page.getByLabel('Data e hora').fill('2030-01-15T10:30');
  await page.getByRole('button', { name: 'Revisar agendamento' }).click();
  await expect(page.getByText('destino', { exact: true })).toBeVisible();
  await noOverflow(page);
  await page.screenshot({ path: info.outputPath('agendamento-revisao.png'), fullPage: true });
  await page.getByRole('button', { name: 'Confirmar agendamento' }).click();
  await expect(page.getByText('Agendamento criado.', { exact: false })).toBeVisible();
  await page.getByRole('button', { name: 'Cancelar agendamento', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Cancelado', exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Limites', exact: true }).click();
  await page.getByLabel('Por operação (R$)').fill('6000');
  await page.getByLabel('Diário (R$)').fill('15000');
  await page.getByRole('button', { name: 'Solicitar aumento', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Pendente', exact: true })).toBeVisible();
  await noOverflow(page);
  await page.getByRole('link', { name: 'Segurança', exact: true }).click();
  await page.getByLabel('Senha atual', { exact: true }).fill('SenhaForte123!');
  await page.getByRole('button', { name: 'Iniciar configuração' }).click();
  await expect(page.getByText('JBSWY3DPEHPK3PXP', { exact: true })).toBeVisible();
  await page.getByLabel('Código do aplicativo').fill('123456');
  await page.getByRole('button', { name: 'Confirmar ativação' }).click();
  await expect(page.getByText('fixture-code-1', { exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Limites', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'TOTP ativado' })).toBeVisible();
  await noOverflow(page);
  await page.screenshot({ path: info.outputPath('totp.png'), fullPage: true });
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
  await page.getByRole('button', { name: 'Guardei os códigos; entrar novamente' }).click();
  await expect(page.getByRole('heading', { name: 'Bom ter você por aqui.' })).toBeVisible();
  expect(errors).toEqual([]);
});

test('gerente deposita, estorna, decide limites e analisa fraude habilitada', async ({
  page,
}, info) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  let depositCalls = 0;
  let saved: { key: string; body: any } | null = null;
  let allowed = false;
  let fraudState = 'PENDING';
  let limitState = 'PENDING';
  const receipt = {
    id: ids.operation,
    kind: 'DEPOSIT',
    amount: '25.50',
    accountId: ids.account,
    createdAt: '2026-11-12T12:00:00Z',
    reversalOf: null,
    destinationAccountId: null,
  };
  await page.route('**/api/v1/**', async (r) => {
    const path = new URL(r.request().url()).pathname;
    if (path.endsWith('/accounts/' + ids.account))
      return r.fulfill({ json: { id: ids.account, status: 'ACTIVE' } });
    if (path.endsWith('/operations/' + ids.operation)) return r.fulfill({ json: receipt });
    if (path.endsWith('/simulated-deposits')) {
      depositCalls++;
      const current = {
        key: r.request().headers()['idempotency-key'],
        body: r.request().postDataJSON(),
      };
      if (!saved) {
        saved = current;
        return r.abort('failed');
      }
      expect(current).toEqual(saved);
      return r.fulfill({ status: 201, json: receipt });
    }
    if (path.endsWith('/deposits/' + ids.operation + '/reversal')) {
      expect(r.request().headers()['idempotency-key']).not.toBe(saved!.key);
      expect(r.request().postDataJSON()).toEqual({ reason: 'Correção do depósito' });
      return r.fulfill({
        status: 201,
        json: { ...receipt, id: ids.request, kind: 'REVERSAL', reversalOf: ids.operation },
      });
    }
    if (path.endsWith('/admin/limit-requests'))
      return r.fulfill({
        json: [
          {
            id: ids.request,
            accountId: ids.account,
            perOperation: '6000.00',
            daily: '15000.00',
            status: limitState,
            createdAt: receipt.createdAt,
          },
        ],
      });
    if (path.endsWith('/limit-requests/' + ids.request + '/decision')) {
      expect(r.request().postDataJSON()).toEqual({ approve: true, reason: 'Análise de limite' });
      limitState = 'APPROVED';
      return r.fulfill({
        json: {
          id: ids.request,
          accountId: ids.account,
          perOperation: '6000.00',
          daily: '15000.00',
          status: limitState,
          createdAt: receipt.createdAt,
          decisionReason: 'Análise de limite',
        },
      });
    }
    if (path.endsWith('/admin/fraud-cases')) {
      if (!allowed) {
        allowed = true;
        return r.fulfill({ status: 403 });
      }
      return r.fulfill({
        json: [
          {
            id: ids.fraud,
            source_account_id: ids.account,
            destination_account_id: ids.key,
            amount: '2000.00',
            rules: 'HIGH_VALUE',
            status: fraudState,
            expires_at: '2030-01-15T12:00:00Z',
            operation_id: fraudState === 'APPROVED' ? ids.operation : null,
          },
        ],
      });
    }
    if (path.endsWith('/fraud-cases/' + ids.fraud + '/decision')) {
      expect(r.request().postDataJSON()).toEqual({
        approve: true,
        reason: 'Transferência verificada',
      });
      fraudState = 'APPROVED';
      return r.fulfill({ json: { id: ids.operation, status: 'COMPLETED' } });
    }
    return r.fulfill({ status: 404, json: { detail: 'Rota inesperada ' + path } });
  });
  await signInRole(page, 'GERENTE');
  expect(await page.getByRole('link', { name: 'Pix interno', exact: true }).count()).toBe(0);
  await page.getByRole('link', { name: 'Gerência', exact: true }).click();
  await page.getByLabel('Conta de destino (UUID)').fill(ids.account);
  await page.getByLabel('Valor em reais').fill('25,50');
  await page.getByLabel('Motivo da operação').fill('Crédito didático');
  await page.getByRole('button', { name: 'Revisar operação' }).click();
  await page.getByRole('button', { name: 'Confirmar operação', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Editar operação' })).toBeDisabled();
  await page.getByRole('link', { name: 'Limites', exact: true }).click();
  await page.getByRole('link', { name: 'Gerência', exact: true }).click();
  await page.getByRole('button', { name: 'Reenviar mesma operação' }).click();
  await expect(page.getByRole('heading', { name: 'Depósito simulado registrado' })).toBeVisible();
  expect(depositCalls).toBe(2);
  await page.getByRole('combobox', { name: 'Operação', exact: true }).selectOption('reversal');
  await page.getByLabel('Depósito original (UUID)').fill(ids.operation);
  await page.getByLabel('Motivo da operação').fill('Correção do depósito');
  await page.getByRole('button', { name: 'Revisar operação' }).click();
  await page.getByRole('button', { name: 'Confirmar operação', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Estorno registrado' })).toBeVisible();
  await page.getByRole('button', { name: 'Consultar casos', exact: true }).click();
  await expect(page.getByText('Seu usuário não está habilitado', { exact: false })).toBeVisible();
  await page.getByRole('button', { name: 'Consultar casos', exact: true }).click();
  await page.getByRole('button', { name: 'Analisar caso ' + ids.fraud, exact: true }).click();
  await expect(page.getByRole('button', { name: 'Aprovar transferência' })).toBeDisabled();
  await page.getByLabel('Motivo da análise').fill('Transferência verificada');
  await page.getByRole('button', { name: 'Aprovar transferência' }).click();
  await expect(page.getByText('Resultado: Concluído')).toBeVisible();
  await noOverflow(page);
  await page.getByRole('button', { name: 'Alternar tema escuro' }).click();
  await page.screenshot({ path: info.outputPath('gerencia.png'), fullPage: true });
  await page.getByRole('link', { name: 'Limites', exact: true }).click();
  await page.getByRole('button', { name: 'Analisar solicitação ' + ids.request }).click();
  await page.getByLabel('Motivo da decisão').fill('Análise de limite');
  await page.getByRole('button', { name: 'Aprovar limite' }).click();
  await expect(page.getByRole('heading', { name: 'Aprovado', exact: true })).toBeVisible();
  expect(errors).toEqual([]);
});

test('auditor consulta eventos, conta e operação sem controles de escrita', async ({
  page,
}, info) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  let reads = 0;
  await page.route('**/api/v1/**', async (r) => {
    expect(r.request().method()).toBe('GET');
    const url = new URL(r.request().url()),
      path = url.pathname;
    if (path.endsWith('/audit-events')) {
      reads++;
      expect(url.searchParams.get('correlation')).toBe(ids.fraud);
      expect(url.searchParams.get('limit')).toBe('10');
      return r.fulfill({
        json: [
          {
            id: ids.request,
            actor_id: ids.account,
            action: 'TRANSFER',
            resource: 'ledger_operations',
            resource_id: ids.operation,
            occurred_at: '2026-11-12T12:00:00Z',
            result: 'COMPLETED',
            correlation_id: ids.fraud,
            origin: 'BUSINESS',
          },
        ],
      });
    }
    if (path.endsWith('/accounts/' + ids.account))
      return r.fulfill({ json: { id: ids.account, status: 'ACTIVE' } });
    if (path.endsWith('/operations/' + ids.operation))
      return r.fulfill({
        json: {
          id: ids.operation,
          kind: 'TRANSFER',
          accountId: ids.account,
          amount: '10.00',
          createdAt: '2026-11-12T12:00:00Z',
        },
      });
    if (path.endsWith('/limit-requests'))
      return r.fulfill({
        json: [
          {
            id: ids.request,
            accountId: ids.account,
            perOperation: '6000.00',
            daily: '15000.00',
            status: 'PENDING',
            createdAt: '2026-11-12T12:00:00Z',
          },
        ],
      });
    return r.fulfill({ status: 404 });
  });
  await signInRole(page, 'AUDITOR');
  expect(await page.getByRole('link', { name: 'Gerência', exact: true }).count()).toBe(0);
  await page.getByRole('link', { name: 'Auditoria', exact: true }).click();
  await page.getByLabel('Correlação UUID (opcional)').fill(ids.fraud);
  await page.getByLabel('Limite de resultados (1 a 100)').fill('10');
  await page.getByRole('button', { name: 'Consultar eventos' }).click();
  await expect(page.getByRole('heading', { name: 'TRANSFER · COMPLETED' })).toBeVisible();
  expect(reads).toBe(1);
  await page.getByLabel('Identificador UUID', { exact: true }).fill(ids.account);
  await page.getByRole('button', { name: 'Consultar identificador' }).click();
  await expect(page.getByText('ACTIVE', { exact: true })).toBeVisible();
  await page.getByRole('combobox', { name: 'Consultar', exact: true }).selectOption('operation');
  await page.getByLabel('Identificador UUID', { exact: true }).fill(ids.operation);
  await page.getByRole('button', { name: 'Consultar identificador' }).click();
  await expect(page.getByRole('heading', { name: 'Pix interno · R$ 10,00' })).toBeVisible();
  await noOverflow(page);
  await page.getByRole('button', { name: 'Alternar tema escuro' }).click();
  await page.screenshot({ path: info.outputPath('auditoria.png'), fullPage: true });
  await page.getByRole('link', { name: 'Limites', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Pendente', exact: true })).toBeVisible();
  expect(await page.getByRole('button', { name: /Aprovar|Rejeitar|Solicitar/ }).count()).toBe(0);
  expect(errors).toEqual([]);
});
