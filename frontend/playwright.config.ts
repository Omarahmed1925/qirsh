import { defineConfig } from '@playwright/test';
import { APP } from './e2e/stack';

/** What everything about money runs in. The other checks are about the page, and run in Chromium only. */
const MONEY = /(money|jars|requests|split|planned|pay-code|held-keys|held-payments|admin|freeze|statement)\.e2e\.ts$/;

export default defineConfig({
  testDir: 'e2e',
  testMatch: '*.e2e.ts', // Not *.test.ts or *.spec.ts: vitest runs those.
  globalSetup: './e2e/stack.ts',
  // One at a time: a test stops the mail server, and three browsers at once need too much memory.
  workers: 1,
  // Never run a failed test again. A bug can show up in 1 run of 4, and a second try would hide it.
  retries: 0,
  forbidOnly: !!process.env.CI,
  timeout: 60_000,
  // So that a run that hangs ends by itself, with its traces, before CI stops the job after 15 minutes.
  globalTimeout: process.env.CI ? 11 * 60_000 : 0,
  expect: { timeout: 10_000 },
  reporter: process.env.CI ? [['list'], ['github']] : 'list',
  use: {
    baseURL: APP,
    viewport: { width: 1440, height: 900 },
    colorScheme: 'light',
    contextOptions: { reducedMotion: 'reduce' },
    actionTimeout: 15_000,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'chromium', use: { browserName: 'chromium' } },
    { name: 'firefox', use: { browserName: 'firefox' }, testMatch: MONEY },
    { name: 'webkit', use: { browserName: 'webkit' }, testMatch: MONEY },
  ],
});
