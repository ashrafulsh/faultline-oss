import { expect, test, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'
import { sendSyslog, SPEAKER } from './syslog.ts'

function sideways(page: Page) {
  return page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
}

for (const address of ['/dev/ui', '/elsewhere']) {
  test(`${address} is no page of the product`, async ({ page }) => {
    const answer = await page.goto(address)

    expect(answer?.status()).toBe(404)
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(await seriousFindings(page)).toEqual([])
  })
}

test('the keyboard can skip the menu', async ({ page }) => {
  await page.goto('/events')
  await page.getByRole('heading', { level: 1 }).waitFor()
  await page.keyboard.press('Tab')
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('main')).toBeFocused()
})

for (const width of [1440, 1280, 768, 390]) {
  test(`the page fits at ${String(width)} px`, async ({ page }) => {
    const line = `${String(Date.now())}${'x'.repeat(200)}`
    await page.setViewportSize({ width, height: 900 })
    await page.goto('/events')
    sendSyslog(SPEAKER, line)
    await expect(page.getByText(line)).toBeVisible()

    expect(await sideways(page)).toBe(0)
    expect(await seriousFindings(page)).toEqual([])
    await page.getByText(line).click()
    await expect(page.getByRole('dialog').getByText(line)).toBeVisible()
    expect(await sideways(page)).toBe(0)
    expect(await seriousFindings(page)).toEqual([])
  })
}

test('the menu of a phone leads to a page', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/elsewhere')
  await page.getByRole('button', { name: 'Open the menu' }).press('Enter')
  await page.getByRole('dialog').getByRole('link', { name: 'Events' }).press('Enter')

  await expect(page.getByRole('heading', { level: 1, name: 'Received events' })).toBeVisible()
})
