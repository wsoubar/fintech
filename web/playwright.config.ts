import { defineConfig, devices } from '@playwright/test';
export default defineConfig({
  testDir: './e2e',
  outputDir: process.env['FINTECH_E2E_REAL'] === '1' ? 'test-results/real' : 'test-results/mock',
  fullyParallel: true,
  use: {
    actionTimeout: 15000,
    baseURL: process.env['FINTECH_WEB_URL'] || 'http://127.0.0.1:4200',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'celular', use: { ...devices['Pixel 7'] } },
  ],
  webServer: process.env['FINTECH_WEB_URL']
    ? undefined
    : {
        command: 'npm start -- --host 127.0.0.1',
        url: 'http://127.0.0.1:4200',
        reuseExistingServer: !process.env['CI'],
      },
});
