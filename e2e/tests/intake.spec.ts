import { expect, test, type Locator } from '@playwright/test'
import { fitsEverywhere } from './fits.ts'
import { giveCode, givePassword, LONG_ENOUGH_FOR_TWO_CODES, NOBODY } from './people.ts'
import { sendSyslog, SPEAKER } from './syslog.ts'

const WRITTEN_AND_READ_MILLIS = 35_000

async function amount(legend: Locator, title: string) {
  const said = await legend.getByRole('listitem').filter({ hasText: title }).textContent()
  return Number(said?.replace(/\D/g, ''))
}

test('an operator finds a line that a device sent among the delivered messages', async ({ page }) => {
  test.setTimeout(3 * WRITTEN_AND_READ_MILLIS)
  sendSyslog(SPEAKER, `first ${String(Date.now())}`)
  await page.goto('/admin/intake')
  const chart = page.getByRole('figure', { name: 'Messages by what became of them' })
  await expect(chart).toBeVisible({ timeout: WRITTEN_AND_READ_MILLIS })
  const before = await amount(chart, 'Delivered')

  sendSyslog(SPEAKER, `counted ${String(Date.now())}`)

  await expect.poll(() => amount(chart, 'Delivered'), { timeout: WRITTEN_AND_READ_MILLIS }).toBeGreaterThan(before)
  expect(await amount(chart, 'Lost')).toBe(0)
  await fitsEverywhere(page)
  await chart.getByRole('button', { name: 'Show as table' }).click()
  await expect(chart.getByRole('table')).toBeVisible()
  await fitsEverywhere(page)
})

test.describe('the platform administrator', () => {
  test.use({ storageState: NOBODY })
  test.setTimeout(LONG_ENOUGH_FOR_TWO_CODES)

  test('sees the disk and what belongs to nobody, and no losses of an operator', async ({ page }) => {
    await page.goto('/admin/intake')
    await givePassword(page, 'root.platform')
    await giveCode(page, 'root.platform')

    await expect(page.getByRole('meter', { name: 'Disk for waiting events' })).toHaveAttribute('aria-valuetext', /MiB/)
    await expect(page.getByRole('heading', { name: 'Messages that belong to no operator' })).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Losses' })).toHaveCount(0)
    await fitsEverywhere(page)
  })
})
