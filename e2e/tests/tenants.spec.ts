import { expect, test, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'
import { fitsEverywhere } from './fits.ts'
import { giveCode, givePassword, LONG_ENOUGH_FOR_TWO_CODES, NOBODY } from './people.ts'

test.use({ storageState: NOBODY })
test.setTimeout(LONG_ENOUGH_FOR_TWO_CODES)

async function open(page: Page, address: string, person: string) {
  await page.goto(address)
  await givePassword(page, person)
  await giveCode(page, person)
}

test('a platform administrator adds an operator, suspends it and lets it work again', async ({ page }) => {
  const mark = Date.now().toString(36)
  await open(page, '/', 'root.platform')
  await expect(page.getByRole('heading', { level: 1, name: 'Operators' })).toBeVisible()
  await expect(page.getByRole('row', { name: 'veldmark' })).toContainText('Working')
  await fitsEverywhere(page)

  await page.getByRole('button', { name: 'Add operator' }).click()
  await page.getByLabel('Name', { exact: true }).fill(`Aalto Net ${mark}`)
  await page.getByLabel('Short name').fill('veldmark')
  await page.getByLabel('Time zone').fill('helsinki')
  await page.getByLabel('Time zone').press('Enter')
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add operator' }).click()
  await expect(page.getByText('Another operator has the short name veldmark')).toBeVisible()
  await page.getByLabel('Short name').fill(`aalto-${mark}`)
  await page.getByRole('button', { name: 'Add operator' }).click()
  await expect(page.getByRole('heading', { level: 1, name: `Aalto Net ${mark} is added` })).toBeVisible()
  await expect(page.getByText(`scripts/people.py admin aalto-${mark}`)).toBeVisible()
  await fitsEverywhere(page)

  await page.getByRole('button', { name: 'Show all operators' }).click()
  await page.getByText(`aalto-${mark}`).click()
  const drawer = page.getByRole('dialog', { name: `Aalto Net ${mark}`, exact: true })
  const change = async (action: string, state: string) => {
    await drawer.getByRole('button', { name: action }).click()
    await page.getByRole('dialog', { name: `${action}: Aalto Net ${mark}` }).getByRole('button', { name: action }).click()
    await expect(drawer.getByText(state, { exact: true })).toBeVisible()
  }
  await change('Suspend operator', 'Suspended')
  await change('Let operator work again', 'Working')
  await change('Suspend operator', 'Suspended')
  expect(await seriousFindings(page)).toEqual([])

  await page.goto('/admin/audit')
  await page.getByRole('row', { name: 'Operator status changed' }).first().click()
  const entry = page.getByRole('dialog', { name: 'Operator status changed' })
  await expect(entry.getByRole('row', { name: 'status ACTIVE SUSPENDED' })).toBeVisible()
  await expect(entry.getByRole('row', { name: `slug aalto-${mark}` })).toBeVisible()
  await expect(entry.getByText('root.platform')).toBeVisible()
  expect(await seriousFindings(page)).toEqual([])
  await page.keyboard.press('Escape')
  await expect(entry).toBeHidden()
  await page.getByRole('button', { name: 'Verify chain' }).click()
  await expect(page.getByText(/^Chain is intact, [\d,]+ entries\.$/)).toBeVisible()
  const file = page.waitForEvent('download')
  await page.getByRole('button', { name: 'Save as CSV' }).click()
  expect((await file).suggestedFilename()).toBe('audit-inventory.csv')
  await fitsEverywhere(page)
})

test('a tenant administrator changes a setting and finds it again', async ({ page }) => {
  await open(page, '/admin/settings', 'petra.noor')
  const hold = page.getByLabel('Hold a page for')
  const before = Number(await hold.inputValue())
  const wanted = String(before === 20 ? 21 : 20)
  await fitsEverywhere(page)

  await hold.fill('61')
  await page.getByRole('button', { name: 'Save settings' }).click()
  await expect(page.getByText('Write a whole number from 0 to 60.')).toBeVisible()
  await hold.fill(wanted)
  await page.getByRole('button', { name: 'Save settings' }).click()
  await expect(page.getByText('Settings saved.')).toBeVisible()
  await page.reload()
  await expect(hold).toHaveValue(wanted)
})
