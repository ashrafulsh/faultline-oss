import { defineConfig, devices } from '@playwright/test'
import { MIRA } from './tests/people.ts'

export default defineConfig({
  testDir: 'tests',
  testIgnore: 'gallery.spec.ts',
  forbidOnly: Boolean(process.env['CI']),
  workers: 1,
  retries: 0,
  timeout: 30_000,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    ...devices['Desktop Chrome'],
    baseURL: 'http://localhost:21100',
    contextOptions: { reducedMotion: 'reduce' },
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'sign-in', testMatch: 'sign-in.setup.ts' },
    { name: 'product', dependencies: ['sign-in'], use: { storageState: MIRA } },
  ],
})
