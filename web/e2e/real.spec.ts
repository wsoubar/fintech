import { expect, test } from '@playwright/test';

test.skip(process.env['FINTECH_E2E_REAL'] !== '1', 'Requer API real e banco isolado de testes');
test('cadastro → login → abertura → consulta → logout na API real', async ({ page }) => {
  const email = `front-${crypto.randomUUID()}@example.com`;
  const password = `Ficticia-${crypto.randomUUID()}`;
  await page.goto('/cadastro');
  await page.getByLabel('E-mail', { exact: true }).fill(email);
  await page.getByLabel('Senha', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Criar meu acesso' }).click();
  await expect(page.getByRole('status')).toContainText('Cadastro realizado');
  await page.getByRole('link', { name: 'Entrar na conta' }).click();
  await page.getByLabel('E-mail', { exact: true }).fill(email);
  await page.getByLabel('Senha', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Entrar na conta' }).click();
  await page.getByRole('button', { name: 'Abrir minha conta' }).click();
  await expect(page.locator('.balance')).toContainText('R$ 0,00');
  await expect(page.locator('.account-id')).not.toBeEmpty();
  await page.getByRole('button', { name: 'Sair', exact: true }).click();
  await expect(page).toHaveURL(/entrar/);
});
