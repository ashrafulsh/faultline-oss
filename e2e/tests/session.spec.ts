import { expect, test, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'
import { giveCode, givePassword, NOBODY } from './people.ts'

async function fits(page: Page, width: number) {
  await page.setViewportSize({ width, height: 900 })
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0)
}

async function fitsEverywhere(page: Page) {
  await fits(page, 1440)
  await fits(page, 1280)
  await fits(page, 768)
  await fits(page, 390)
  await page.setViewportSize({ width: 1440, height: 900 })
  expect(await seriousFindings(page)).toEqual([])
}

test.describe('with a session', () => {
  test('a page without its permission names the permission', async ({ page }) => {
    await page.goto('/admin/access')

    await expect(page.getByRole('heading', { level: 1, name: 'No access' })).toBeVisible()
    await expect(page.getByText('tenant-setting:manage')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Access' })).toHaveCount(0)
    await fitsEverywhere(page)
  })

  test('a change without the token of the page is refused', async ({ page }) => {
    await page.goto('/events')
    const answer = await page.request.post('/api/fault/v1/slice-events', { data: {} })

    expect(answer.status()).toBe(403)
    expect(await answer.json()).toMatchObject({ code: 'csrf' })
  })
})

test.describe('without a session', () => {
  test.use({ storageState: NOBODY })

  test('F02 T-09: an operator signs in without a code, no token reaches the browser, and signing out ends it', async ({ page, context }) => {
    const answers: string[] = []
    page.on('response', async (response) => {
      if (response.url().includes('/api/')) answers.push(await response.text().catch(() => ''))
    })
    await page.goto('/events?open=7')
    await expect(page.getByLabel('Username')).toBeVisible()
    await fitsEverywhere(page)
    await givePassword(page, 'mira.holt')
    await expect(page.getByText('Mira Holt')).toBeVisible()
    await expect(page.getByText('Veldmark Telecom')).toBeVisible()
    expect(new URL(page.url()).search).toBe('?open=7')

    const kept = await page.evaluate(() => JSON.stringify([{ ...localStorage }, { ...sessionStorage }, document.cookie]))
    const cookies = (await context.cookies('http://localhost:21100')).filter(({ name }) => name === 'FLSESSION')
    expect(cookies).toMatchObject([{ httpOnly: true, secure: true, sameSite: 'Lax', path: '/' }])
    expect(answers.length).toBeGreaterThan(0)
    for (const text of [kept, ...answers, ...cookies.map(({ value }) => value)]) expect(text).not.toContain('eyJ')

    await page.getByRole('dialog').getByRole('button', { name: 'Close' }).click()
    await page.getByRole('button', { name: 'Sign out' }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'You are signed out' })).toBeVisible()
    await context.addCookies(cookies)
    await page.goto('/events')
    await expect(page.getByLabel('Username')).toBeVisible()
  })

  test('a tenant administrator is asked for a code and sees who may do what', async ({ page }) => {
    await page.goto('/admin/access')
    await givePassword(page, 'petra.noor')
    await expect(page.getByLabel('One-time code')).toBeVisible()
    await expect(page.getByText('Petra Noor')).toHaveCount(0)
    await fitsEverywhere(page)
    await giveCode(page, 'petra.noor')

    await expect(page.getByRole('heading', { level: 1, name: 'Access' })).toBeVisible()
    await expect(page.getByRole('row', { name: 'alarm:force-clear' })).toContainText('Yes')
    await fitsEverywhere(page)
  })

  test('F02 T-09: a supervisor does not get in with the password alone', async ({ page }) => {
    await page.goto('/')
    await givePassword(page, 'tomas.riel')
    await expect(page.getByLabel('One-time code')).toBeVisible()

    await page.goto('/events')
    await expect(page.getByRole('heading', { name: 'Received events' })).toHaveCount(0)
    await expect(page.getByLabel('Username')).toBeVisible()
  })

  test('a wrong password says so and lets nobody in', async ({ page }) => {
    await page.goto('/')
    await page.getByLabel('Username').fill('nobody.here')
    await page.getByRole('textbox', { name: 'Password' }).fill('wrong password')
    await page.getByRole('button', { name: 'Sign in' }).click()

    await expect(page.getByText('Invalid username or password.')).toBeVisible()
    await fitsEverywhere(page)
  })

  for (const [reason, title] of [
    ['away', 'Sign-in is away'],
    ['limited', 'Too many sign-ins'],
    ['failed', 'Sign-in did not work'],
    ['ended', 'You are signed out'],
  ]) {
    test(`the page "${String(title)}" needs no session`, async ({ page }) => {
      await page.goto(`/sign-in/${String(reason)}`)

      await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible()
      await fitsEverywhere(page)
    })
  }
})
