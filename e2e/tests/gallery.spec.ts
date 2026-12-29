import { expect, test, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'

const PARTS = ['alarms', 'difficult-rows', 'table-states', 'wide-table', 'places', 'map', 'files', 'states', 'form', 'values', 'actions', 'charts']
const WIDTHS = [1440, 1280, 768, 390]
const PICTURED = [1440, 390]

const LONG_ID = '019430c2-7a00-7000-8000-00000000beef'

let complaints: string[] = []

test.beforeEach(({ page, baseURL }) => {
  complaints = []
  page.on('console', (message) => {
    if (message.type() === 'error') complaints.push(message.text())
  })
  page.on('pageerror', (error) => complaints.push(error.message))
  page.on('request', (request) => {
    if (!request.url().startsWith(`${String(baseURL)}/`) && !request.url().startsWith('data:')) complaints.push(`foreign request ${request.url()}`)
  })
})

async function open(page: Page, part: string, width = 1440) {
  await page.setViewportSize({ width, height: 900 })
  await page.goto(`/dev/ui/${part}`)
  await page.getByRole('heading', { level: 1 }).waitFor()
  await page.evaluate(() => document.fonts.ready)
}

function sideways(page: Page) {
  return page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
}

function expected(part: string) {
  return part === 'states' ? [expect.stringContaining('This part stops on purpose.')] : []
}

test.afterEach(({ page }) => {
  expect(complaints).toEqual(expected(new URL(page.url()).pathname.split('/').at(-1) ?? ''))
})

for (const part of PARTS) {
  for (const width of WIDTHS) {
    test(`${part} at ${String(width)} px`, async ({ page }) => {
      await open(page, part, width)
      expect(await sideways(page)).toBe(0)
      expect(await seriousFindings(page)).toEqual([])
      if (PICTURED.includes(width)) await expect(page).toHaveScreenshot(`${part}-${String(width)}.png`, { fullPage: true })
    })
  }
}

for (const part of ['alarms', 'states', 'form', 'values', 'charts']) {
  test(`${part} in light colours`, async ({ page }) => {
    await open(page, part)
    await page.getByRole('button', { name: 'Light colours' }).click()
    await expect(page.getByRole('button', { name: 'Dark colours' })).toBeFocused()
    expect(await seriousFindings(page)).toEqual([])
    await expect(page).toHaveScreenshot(`${part}-light.png`, { fullPage: true })
  })
}

for (const width of PICTURED) {
  test(`open row at ${String(width)} px`, async ({ page }) => {
    await open(page, 'alarms?open=AL-004005', width)
    await expect(page.getByRole('dialog')).toBeVisible()
    expect(await seriousFindings(page)).toEqual([])
    await expect(page).toHaveScreenshot(`open-row-${String(width)}.png`)
  })

  test(`refused form at ${String(width)} px`, async ({ page }) => {
    await open(page, 'form', width)
    const refused = page.getByRole('region', { name: 'Refused fields' })
    await refused.getByRole('button', { name: 'Save site' }).click()
    await expect(refused.getByLabel('Name')).toBeFocused()
    await expect(refused.getByText('Two fields need a change.')).toBeInViewport()
    const help = await refused.getByText('Devices of the site have addresses in it.').boundingBox()
    const save = await refused.getByRole('button', { name: 'Save site' }).boundingBox()
    expect((save?.y ?? 0) - (help?.y ?? 0) - (help?.height ?? 0)).toBeGreaterThanOrEqual(16)
    const newer = page.getByRole('region', { name: 'Changed by somebody else' })
    await newer.getByRole('button', { name: 'Save site' }).click()
    await expect(newer.getByRole('button', { name: 'Load the newer version' })).toBeVisible()
    await page.getByRole('region', { name: 'Saved' }).getByRole('button', { name: 'Save site' }).click()
    await expect(page.getByText('Site saved.')).toBeVisible()
    expect(await seriousFindings(page)).toEqual([])
    await page.evaluate(() => {
      scrollTo(0, 0)
    })
    await expect(page).toHaveScreenshot(`refused-form-${String(width)}.png`, { fullPage: true })
  })

  test(`confirmation at ${String(width)} px`, async ({ page }) => {
    await open(page, 'actions', width)
    await page.getByRole('button', { name: 'Terminate alarm' }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByRole('textbox').fill('The device was removed')
    await dialog.getByRole('button', { name: 'Terminate alarm' }).click()
    await expect(dialog.getByRole('alert')).toBeVisible()
    expect(await seriousFindings(page)).toEqual([])
    await expect(page).toHaveScreenshot(`confirmation-${String(width)}.png`)
  })
}

test('a place opens with the keyboard and says that it is chosen', async ({ page }) => {
  await open(page, 'places')
  await page.getByRole('button', { name: 'What is in Halberg' }).press('Enter')
  const inside = page.getByRole('button', { name: 'สถานีกลาง', exact: true })
  await inside.press('Enter')
  await expect(inside).toHaveAttribute('aria-current', 'true')
  expect(await seriousFindings(page)).toEqual([])
  await expect(page).toHaveScreenshot('places-open.png')
})

test('the map shows what belongs to a chosen part', async ({ page }) => {
  await open(page, 'map')
  await page.getByRole('combobox', { name: 'Find on the map' }).fill('Halberg core')
  await page.getByRole('combobox', { name: 'Find on the map' }).press('Enter')
  await page.waitForTimeout(500)
  expect(await seriousFindings(page)).toEqual([])
  await expect(page).toHaveScreenshot('map-chosen.png')
})

test('the menu opens on a phone and Escape gives the focus back', async ({ page }) => {
  await open(page, 'values', 390)
  const button = page.getByRole('button', { name: 'Open the menu' })
  await button.press('Enter')
  await expect(page.getByRole('dialog').getByRole('link', { name: 'Alarms' })).toBeVisible()
  await expect(page).toHaveScreenshot('menu-390.png')
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toBeHidden()
  await expect(button).toBeFocused()
})

test('a row opens and closes with the keyboard and keeps the focus', async ({ page }) => {
  await open(page, 'alarms')
  const row = page.getByRole('row').nth(4)
  await row.focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toBeHidden()
  await expect(row).toBeFocused()
})

test('Escape in a confirmation closes only the confirmation', async ({ page }) => {
  await open(page, 'alarms?open=AL-004005')
  await page.getByRole('button', { name: 'Terminate alarm' }).click()
  await expect(page.getByRole('dialog', { name: 'Terminate alarm: AL-004005' })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog', { name: 'Terminate alarm: AL-004005' })).toBeHidden()
  await expect(page.getByRole('dialog', { name: /AL-004005$/ })).toBeVisible()
})

test('a shortened id is copied whole, also with the row around it', async ({ page, context }) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write'])
  await open(page, 'values')
  await page.getByRole('region', { name: 'Numbers of things' }).evaluate((part) => getSelection()?.selectAllChildren(part))
  await page.keyboard.press('ControlOrMeta+c')
  const copied = await page.evaluate(() => navigator.clipboard.readText())
  expect(copied.split(/\s+/)).toContain(LONG_ID)
})

test('a long amount stays inside its column, and a text that is cut is whole in its title', async ({ page }) => {
  await open(page, 'difficult-rows')
  const cut = await page.locator('.ant-table-tbody td').evaluateAll((cells) => cells.filter((cell) => cell.scrollWidth > cell.clientWidth).map((cell) => cell.textContent))
  expect(cut).toEqual([])
  const lost = await page.locator('.ant-table-tbody .fl-one-line').evaluateAll((texts) =>
    texts.filter((text) => text.scrollWidth > text.clientWidth && text.closest('[title]')?.getAttribute('title') !== text.textContent).map(({ textContent }) => textContent),
  )
  expect(lost).toEqual([])
})

test('a long list keeps its scrollbars in view', async ({ page }) => {
  await page.clock.install()
  await open(page, 'wide-table')
  await page.clock.runFor(10_000)
  await expect(page.locator('.ant-table-tbody-virtual-scrollbar-vertical')).toBeVisible()
  await expect(page.locator('.ant-table-tbody-virtual-scrollbar-horizontal')).toBeVisible()
})

test('a long list is walked through with the keys', async ({ page }) => {
  await open(page, 'wide-table')
  const rows = page.locator('.ant-table-tbody-virtual-holder')
  await rows.focus()
  await page.keyboard.press('End')
  await expect(page.getByText('AL-014000', { exact: true })).toBeInViewport()
  await page.keyboard.press('Home')
  await expect(page.getByText('AL-004001', { exact: true })).toBeInViewport()
})

test('at 1440 by 900 at least 20 alarms are in view', async ({ page }) => {
  await open(page, 'alarms')
  const seen = await page.locator('.ant-table-tbody tr.fl-opens').evaluateAll((rows) => rows.filter((row) => row.getBoundingClientRect().bottom <= innerHeight).length)
  expect(seen).toBeGreaterThanOrEqual(20)
})

test('digits have the same width', async ({ page }) => {
  await open(page, 'values')
  const [ones, eights] = await Promise.all(['11,111', '88,888'].map((text) => page.getByText(text, { exact: true }).evaluate((amount) => amount.getBoundingClientRect().width)))
  expect(ones).toBeGreaterThan(0)
  expect(ones).toBe(eights)
})

test('map looks the same when its fonts come late', async ({ page }) => {
  await page.route('**/*.woff2', async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 1_500))
    await route.continue()
  })
  await open(page, 'map')
  await expect(page).toHaveScreenshot('map-1440.png', { fullPage: true })
})

test('without its fonts the page keeps its layout', async ({ page }) => {
  const widths = () =>
    page.evaluate(() => {
      const families = [document.body, document.querySelector('.ant-table') ?? document.body].map((part) => getComputedStyle(part).fontFamily)
      return Promise.all(
        families.flatMap((family) => [`400 100px ${family}`, `600 100px ${family}`]).map(async (font) => {
          await document.fonts.load(font).catch(() => [])
          const sample = document.createElement('span')
          sample.style.cssText = `font:${font};position:absolute;white-space:nowrap`
          sample.textContent = 'Link down on port 1/1/7 of dst-core-02, raised 14:07:33, 1,204 repeats since then, acknowledged'
          document.body.append(sample)
          const { width } = sample.getBoundingClientRect()
          sample.remove()
          return width
        }),
      )
    })
  const loaded = () => page.evaluate(() => [...document.fonts].filter(({ status, family }) => status === 'loaded' && family.includes('Barlow') && !family.includes('stand-in')).length)
  await open(page, 'wide-table')
  const own = await widths()
  expect(await loaded()).toBeGreaterThanOrEqual(4)
  await page.route('**/*.woff2', (route) => route.abort())
  await page.reload()
  await page.getByRole('heading', { level: 1 }).waitFor()
  const standIn = await widths()
  expect(await loaded()).toBe(0)
  expect(await sideways(page)).toBe(0)
  complaints = complaints.filter((complaint) => !complaint.includes('ERR_FAILED'))
  standIn.forEach((width, face) => {
    expect(Math.abs(width / (own[face] ?? 0) - 1), `face ${String(face)}`).toBeLessThan(0.02)
  })
})
