import { expect, test } from '@playwright/test'
import { givePassword, MIRA } from './people.ts'

test('sign in as an operator', async ({ page }) => {
  await page.goto('/')
  await givePassword(page, 'mira.holt')
  await expect(page.getByRole('heading', { level: 1, name: 'Received events' })).toBeVisible()
  await page.context().storageState({ path: MIRA })
})
