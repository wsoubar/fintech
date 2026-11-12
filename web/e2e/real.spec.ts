import { expect, test, Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { createHmac, randomUUID } from 'node:crypto';
import AxeBuilder from '@axe-core/playwright';

test.skip(process.env['FINTECH_E2E_REAL'] !== '1', 'Requer Compose exclusivo de testes');
test.describe.configure({ mode: 'serial' });
const project = process.env['FINTECH_E2E_PROJECT'];
function sql(query: string) {
  if (!project?.startsWith('fintech-e2e-')) throw new Error('Use projeto exclusivo fintech-e2e-*');
  return execFileSync(
    'docker',
    [
      'compose',
      '-p',
      project,
      'exec',
      '-T',
      'db',
      'psql',
      '-U',
      'fintech',
      '-d',
      'fintech',
      '-At',
      '-v',
      'ON_ERROR_STOP=1',
      '-c',
      query,
    ],
    { cwd: '..', encoding: 'utf8' },
  ).trim();
}
function totp(secret: string, offset = 0) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  const bits = [...secret].map((c) => alphabet.indexOf(c).toString(2).padStart(5, '0')).join('');
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000) + offset));
  const digest = createHmac('sha1', key).update(counter).digest();
  return ((digest.readUInt32BE(digest[19] & 15) & 0x7fffffff) % 1000000)
    .toString()
    .padStart(6, '0');
}
async function login(page: Page, email: string, password: string, factor = '') {
  await page.goto('/entrar');
  await page.getByLabel('E-mail', { exact: true }).fill(email);
  await page.getByLabel('Senha', { exact: true }).fill(password);
  if (factor) await page.getByLabel('Código de autenticação').fill(factor);
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await expect(page.getByRole('heading', { name: 'Visão geral' })).toBeVisible();
}
async function a11y(page: Page) {
  for (let i = 0; i < 2; i++) {
    expect(
      (await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze())
        .violations,
    ).toEqual([]);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(
      true,
    );
    await page.getByRole('button', { name: 'Alternar tema escuro' }).click();
  }
}

test('jornada financeira real: cliente, gerente, antifraude, auditor e TOTP', async ({
  context,
}, info) => {
  test.setTimeout(240000);
  const client = await context.newPage();
  const manager = await context.newPage();
  const recipient = await context.newPage();
  const auditor = await context.newPage();
  const errors: string[] = [];
  for (const p of [client, manager, recipient, auditor])
    p.on('pageerror', (e) => errors.push(e.message));
  const password = `Ficticia-${randomUUID()}`;
  const emails = Array.from({ length: 4 }, () => `${randomUUID()}@example.test`);
  const users: string[] = [];
  // Cadastro e abertura pelo navegador, sem interceptação HTTP.
  for (const [i, p] of [client, recipient, manager, auditor].entries()) {
    await p.goto('/cadastro');
    await p.getByLabel('E-mail', { exact: true }).fill(emails[i]);
    await p.getByLabel('Senha', { exact: true }).fill(password);
    const response = p.waitForResponse(
      (r) => r.url().endsWith('/auth/register') && r.request().method() === 'POST',
    );
    await p.getByRole('button', { name: 'Criar meu acesso' }).click();
    const result = await response;
    expect(result.status()).toBe(201);
    users.push((await result.json()).id);
  }
  // Papéis não possuem cadastro público; provisionamento só no banco isolado.
  sql(
    `update app_users set role='GERENTE' where id='${users[2]}'; update app_users set role='AUDITOR' where id='${users[3]}';`,
  );
  await login(client, emails[0], password);
  await client.getByRole('button', { name: 'Abrir minha conta' }).click();
  await expect(client.locator('.balance')).toContainText('R$ 0,00');
  const source = (await client.locator('.account-id').innerText()).match(/[0-9a-f-]{36}/)![0];
  let refreshes = 0;
  client.on('response', (response) => {
    if (response.url().endsWith('/auth/refresh') && response.status() === 200) refreshes++;
  });
  let expired = false;
  await client.route('**/api/v1/accounts/me', async (route) => {
    if (!expired) {
      expired = true;
      const token = route.request().headers()['authorization'].slice(7).split('.');
      const payload = JSON.parse(Buffer.from(token[1], 'base64url').toString());
      payload.exp = Math.floor(Date.now() / 1000) - 120;
      payload.iat = payload.exp - 600;
      const content = token[0] + '.' + Buffer.from(JSON.stringify(payload)).toString('base64url');
      const signature = createHmac(
        'sha256',
        Buffer.from(process.env['APP_JWT_SECRET_BASE64']!, 'base64'),
      )
        .update(content)
        .digest('base64url');
      await route.continue({
        headers: {
          ...route.request().headers(),
          authorization: 'Bearer ' + content + '.' + signature,
        },
      });
    } else await route.continue();
  });
  await client.getByRole('link', { name: 'Extrato', exact: true }).click();
  await client.getByRole('link', { name: 'Visão geral', exact: false }).click();
  await expect(client.locator('.balance')).toContainText('R$ 0,00');
  expect(refreshes).toBe(1);
  await expect(client.locator('main')).toBeFocused();
  await client.unroute('**/api/v1/accounts/me');
  await a11y(client);
  await login(recipient, emails[1], password);
  await recipient.getByRole('button', { name: 'Abrir minha conta' }).click();
  await expect(recipient.locator('.balance')).toContainText('R$ 0,00');
  const destination = (await recipient.locator('.account-id').innerText()).match(
    /[0-9a-f-]{36}/,
  )![0];
  await recipient.getByRole('link', { name: 'Pix interno', exact: true }).click();
  await recipient.getByRole('button', { name: 'Criar chave', exact: true }).click();
  await expect(recipient.locator('.key')).not.toBeEmpty();
  const key = (await recipient.locator('.key').innerText()).trim();
  await a11y(recipient);
  await login(manager, emails[2], password);
  await manager.getByRole('link', { name: 'Gerência', exact: true }).click();
  await manager.getByRole('button', { name: 'Consultar casos', exact: true }).click();
  await expect(
    manager.getByText('Seu usuário não está habilitado', { exact: false }),
  ).toBeVisible();
  sql(`insert into fraud_reviewers(user_id) values ('${users[2]}');`);
  await manager.getByLabel('Conta de destino (UUID)').fill(source);
  await manager.getByLabel('Valor em reais').fill('100');
  await manager.getByLabel('Motivo da operação').fill('Crédito fictício E2E');
  await manager.getByRole('button', { name: 'Revisar operação' }).click();
  const depositResponse = manager.waitForResponse(
    (r) => r.url().endsWith('/simulated-deposits') && r.request().method() === 'POST',
  );
  await manager.getByRole('button', { name: 'Confirmar operação', exact: true }).click();
  const deposit = await (await depositResponse).json();
  await expect(
    manager.getByRole('heading', { name: 'Depósito simulado registrado' }),
  ).toBeVisible();
  await a11y(manager);
  await client.getByRole('link', { name: 'Extrato', exact: true }).click();
  await expect(client.locator('.movement')).toHaveCount(1);
  await client.getByRole('button', { name: 'Ver comprovante' }).click();
  await expect(client.getByRole('region', { name: 'Comprovante', exact: true })).toContainText(
    deposit.id,
  );
  await a11y(client);
  // Perda real da resposta após processamento: reenvio conserva UUID/corpo.
  await client.getByRole('link', { name: 'Pix interno', exact: true }).click();
  let first: { key?: string; body: string | null } | undefined;
  await client.route('**/api/v1/transfers', async (route) => {
    if (!first) {
      first = {
        key: route.request().headers()['idempotency-key'],
        body: route.request().postData(),
      };
      await route.fetch();
      await route.abort('failed');
    } else {
      expect({
        key: route.request().headers()['idempotency-key'],
        body: route.request().postData(),
      }).toEqual(first);
      await route.continue();
    }
  });
  async function pix(amount: string) {
    await client.getByLabel('Chave aleatória do destinatário').fill(key);
    await client.getByLabel('Valor em reais', { exact: true }).fill(amount);
    await client.getByLabel('Descrição (opcional)').fill('E2E fictício');
    await client.getByRole('button', { name: 'Consultar e revisar' }).click();
    await client.getByRole('button', { name: 'Confirmar transferência' }).click();
  }
  await pix('1');
  await client.getByRole('button', { name: 'Reenviar mesma transferência' }).click();
  await expect(client.getByRole('region', { name: 'Resultado da transferência' })).toContainText(
    'Concluída',
  );
  await client.unroute('**/api/v1/transfers');
  expect(
    sql(`select count(*) from ledger_operations where account_id='${source}' and kind='TRANSFER';`),
  ).toBe('1');
  // Sexta transferência em um minuto entra em análise por frequência.
  for (let i = 0; i < 5; i++) {
    await pix('1');
    await expect(client.getByRole('region', { name: 'Resultado da transferência' })).toContainText(
      i === 4 ? 'Saldo reservado' : 'Concluída',
    );
  }
  const caseId = sql(
    `select id from fraud_cases where source_account_id='${source}' and status='PENDING';`,
  );
  await manager.getByRole('button', { name: 'Consultar casos', exact: true }).click();
  await manager.getByRole('button', { name: 'Analisar caso ' + caseId, exact: true }).click();
  await manager.getByLabel('Motivo da análise').fill('Origem fictícia confirmada');
  await manager.getByRole('button', { name: 'Aprovar transferência' }).click();
  await expect(manager.getByText('Resultado: Concluído')).toBeVisible();
  await client.getByRole('button', { name: 'Atualizar situação' }).click();
  await expect(client.getByRole('region', { name: 'Resultado da transferência' })).toContainText(
    'Concluída',
  );
  await a11y(client);
  await expect(client.locator('.field-error')).toHaveCount(0);
  await client.screenshot({ path: info.outputPath('pix-real.png'), fullPage: true });
  // Limites: pedido pelo cliente, decisão pelo gerente, leitura pelo auditor.
  await client.getByRole('link', { name: 'Limites', exact: true }).click();
  await client.getByLabel('Por operação (R$)').fill('6000');
  await client.getByLabel('Diário (R$)').fill('15000');
  const limitResponse = client.waitForResponse(
    (r) => r.url().endsWith('/limit-requests') && r.request().method() === 'POST',
  );
  await client.getByRole('button', { name: 'Solicitar aumento', exact: true }).click();
  const limit = await (await limitResponse).json();
  await manager.getByRole('link', { name: 'Limites', exact: true }).click();
  await manager.getByRole('button', { name: 'Analisar solicitação ' + limit.id }).click();
  await manager.getByLabel('Motivo da decisão').fill('Limite didático aprovado');
  await manager.getByRole('button', { name: 'Aprovar limite' }).click();
  await expect(
    manager
      .locator('.record')
      .filter({ hasText: limit.id })
      .getByRole('heading', { name: 'Aprovado', exact: true }),
  ).toBeVisible();
  await a11y(manager);
  // Criação/cancelamento reais; execução pelo job com vencimento ajustado só no banco de testes.
  await client.getByRole('link', { name: 'Agendamentos', exact: true }).click();
  async function schedule() {
    await client.getByLabel('Chave de destino', { exact: true }).fill(key);
    await client.getByLabel('Valor em reais', { exact: true }).fill('1');
    await client.getByLabel('Data e hora').fill('2030-01-15T10:30');
    await client.getByRole('button', { name: 'Revisar agendamento' }).click();
    const response = client.waitForResponse(
      (r) => r.url().endsWith('/schedules') && r.request().method() === 'POST',
    );
    await client.getByRole('button', { name: 'Confirmar agendamento' }).click();
    return (await response).json();
  }
  await schedule();
  await client.getByRole('button', { name: 'Cancelar agendamento', exact: true }).click();
  await expect(client.getByRole('heading', { name: 'Cancelado', exact: true })).toBeVisible();
  const scheduled = await schedule();
  sql(`update transfer_schedules set due_at=now()-interval '1 second' where id='${scheduled.id}';`);
  await expect
    .poll(() => sql(`select status from transfer_schedules where id='${scheduled.id}';`), {
      timeout: 30000,
    })
    .toMatch(/COMPLETED|REVIEW/);
  if (sql(`select status from transfer_schedules where id='${scheduled.id}';`) === 'REVIEW') {
    const id = sql(`select fraud_case_id from transfer_schedules where id='${scheduled.id}';`);
    await manager.getByRole('link', { name: 'Gerência', exact: true }).click();
    await manager.getByRole('button', { name: 'Consultar casos', exact: true }).click();
    await manager.getByRole('button', { name: 'Analisar caso ' + id, exact: true }).click();
    await manager.getByLabel('Motivo da análise').fill('Agendamento fictício confirmado');
    await manager.getByRole('button', { name: 'Aprovar transferência' }).click();
    await expect(manager.getByText('Resultado: Concluído')).toBeVisible();
  }
  await client.getByRole('button', { name: 'Atualizar situação', exact: true }).click();
  await expect(client.getByRole('region', { name: 'Detalhe do agendamento' })).toContainText(
    'Concluído',
  );
  await a11y(client);
  await recipient.getByRole('link', { name: 'Extrato', exact: true }).click();
  await expect(recipient.locator('.movement')).toHaveCount(7);
  await recipient.getByRole('button', { name: 'Ver comprovante' }).first().click();
  await expect(recipient.getByRole('region', { name: 'Comprovante', exact: true })).toContainText(
    '1,00',
  );
  expect(
    sql(
      `select coalesce(sum(case when p.side='CREDIT' then p.amount else -p.amount end),0) from ledger_postings p join customer_accounts a on a.ledger_account_id=p.ledger_account_id where a.id='${destination}';`,
    ),
  ).toBe('7.00');
  // Estorno integral após outro depósito, sem tocar no financiamento da jornada.
  await manager.getByRole('link', { name: 'Gerência', exact: true }).click();
  await manager.getByLabel('Conta de destino (UUID)').fill(source);
  await manager.getByLabel('Valor em reais').fill('10');
  await manager.getByLabel('Motivo da operação').fill('Estorno E2E');
  await manager.getByRole('button', { name: 'Revisar operação' }).click();
  const extraResponse = manager.waitForResponse(
    (r) => r.url().endsWith('/simulated-deposits') && r.request().method() === 'POST',
  );
  await manager.getByRole('button', { name: 'Confirmar operação', exact: true }).click();
  const extra = await (await extraResponse).json();
  await expect(
    manager.getByRole('heading', { name: 'Depósito simulado registrado' }),
  ).toBeVisible();
  await manager.getByRole('combobox', { name: 'Operação', exact: true }).selectOption('reversal');
  await manager.getByLabel('Depósito original (UUID)').fill(extra.id);
  await manager.getByLabel('Motivo da operação').fill('Estorno E2E');
  await manager.getByRole('button', { name: 'Revisar operação' }).click();
  await manager.getByRole('button', { name: 'Confirmar operação', exact: true }).click();
  await expect(manager.getByRole('heading', { name: 'Estorno registrado' })).toBeVisible();
  await login(auditor, emails[3], password);
  await auditor.getByRole('link', { name: 'Auditoria', exact: true }).click();
  const correlation = sql(
    `select correlation_id from audit_events where resource_id='${deposit.id}' and origin='BUSINESS' limit 1;`,
  );
  await auditor.getByLabel('Correlação UUID (opcional)').fill(correlation);
  await auditor.getByRole('button', { name: 'Consultar eventos' }).click();
  await expect(auditor.locator('.record').first()).toBeVisible();
  await auditor.getByLabel('Identificador UUID', { exact: true }).fill(source);
  await auditor.getByRole('button', { name: 'Consultar identificador' }).click();
  await expect(auditor.getByText('ACTIVE', { exact: true })).toBeVisible();
  await auditor.getByRole('combobox', { name: 'Consultar', exact: true }).selectOption('operation');
  await auditor.getByLabel('Identificador UUID', { exact: true }).fill(deposit.id);
  await auditor.getByRole('button', { name: 'Consultar identificador' }).click();
  await expect(
    auditor.getByRole('heading', { name: 'Depósito simulado · R$ 100,00' }),
  ).toBeVisible();
  await a11y(auditor);
  await auditor.screenshot({ path: info.outputPath('auditoria-real.png'), fullPage: true });
  await auditor.getByRole('link', { name: 'Limites', exact: true }).click();
  expect(await auditor.getByRole('button', { name: /Aprovar|Rejeitar|Solicitar/ }).count()).toBe(0);
  await a11y(auditor);
  // TOTP real calculado sem biblioteca externa; recovery usado uma única vez.
  await client.getByRole('link', { name: 'Segurança', exact: true }).click();
  await client.getByLabel('Senha atual', { exact: true }).fill(password);
  await client.getByRole('button', { name: 'Iniciar configuração' }).click();
  await expect(client.locator('code.secret')).toBeVisible();
  const secret = (await client.locator('code.secret').innerText()).trim();
  await client.getByLabel('Código do aplicativo').fill(totp(secret));
  await client.getByRole('button', { name: 'Confirmar ativação' }).click();
  await expect(client.getByRole('heading', { name: 'TOTP ativado' })).toBeVisible();
  const recovery = await client.locator('.recovery-codes code').first().innerText();
  await a11y(client);
  expect(await client.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
  await client.getByRole('button', { name: 'Guardei os códigos; entrar novamente' }).click();
  await login(client, emails[0], password, recovery);
  await expect(client.locator('.balance')).toContainText('93,00');
  await client.getByRole('button', { name: 'Sair', exact: true }).click();
  expect(
    sql(
      `select count(*) from refresh_tokens where user_id='${users[0]}' and revoked_at is null and consumed_at is null;`,
    ),
  ).toBe('0');
  await expect(client).toHaveURL(/entrar/);
  // O mesmo recovery já consumido deve falhar; TOTP novo autentica na API real.
  await client.getByLabel('E-mail', { exact: true }).fill(emails[0]);
  await client.getByLabel('Senha', { exact: true }).fill(password);
  await client.getByLabel('Código de autenticação').fill(recovery);
  await client.getByRole('button', { name: 'Entrar na conta' }).click();
  await expect(client.getByRole('alert')).toContainText('Credenciais');
  // A API aceita a janela atual +/- 1; o passo seguinte ainda não foi consumido.
  await login(client, emails[0], password, totp(secret, 1));
  await client.getByRole('button', { name: 'Sair', exact: true }).click();
  await expect(client).toHaveURL(/entrar/);
  await client.reload();
  await client.keyboard.press('Tab');
  await expect(client.getByRole('link', { name: 'Ir para o conteúdo' })).toBeFocused();
  await client.keyboard.press('Enter');
  await expect(client.locator('main')).toBeFocused();
  await a11y(client);
  expect(errors).toEqual([]);
});
