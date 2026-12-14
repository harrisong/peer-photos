import { defineConfig } from '@playwright/test';
export default defineConfig({
  testDir: './tests/e2e',
  timeout: 60_000,
  workers: 1,
  use: { baseURL: 'http://127.0.0.1:4173', viewport: { width: 1400, height: 1000 }, ignoreHTTPSErrors: true, trace: 'retain-on-failure', screenshot: 'only-on-failure', launchOptions: { args: ['--ignore-certificate-errors'] } },
  webServer: { command: 'npm run preview -- --port 4173 --strictPort', url: 'http://127.0.0.1:4173', reuseExistingServer: !process.env.CI },
});
