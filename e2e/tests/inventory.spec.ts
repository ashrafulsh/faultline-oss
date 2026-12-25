import { expect, test, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'
import { fitsEverywhere } from './fits.ts'
import { giveCode, givePassword, LONG_ENOUGH_FOR_TWO_CODES, NOBODY } from './people.ts'

test.use({ storageState: NOBODY })
test.setTimeout(2 * LONG_ENOUGH_FOR_TWO_CODES)

const COLUMNS = 'dn,kind,name,role,vendor,model,serial,lifecycle,parent_dn,mgmt_address,mgmt_port,powered_by'

async function pick(page: Page, field: string, wanted: string) {
  await page.getByLabel(field, { exact: true }).fill(wanted)
  await page.getByLabel(field, { exact: true }).press('Enter')
}

async function add(page: Page, name: string, { kind, role }: { kind?: string; role?: string } = {}) {
  await page.getByRole('button', { name: 'Add resource' }).click()
  if (kind) await pick(page, 'Kind', kind)
  if (role) await pick(page, 'Role', role)
  await page.getByLabel('Name', { exact: true }).fill(name)
  await page.getByRole('button', { name: 'Add resource' }).click()
  const drawer = page.getByRole('dialog', { name, exact: true })
  await expect(drawer.getByRole('tab', { name: 'Planned' })).toBeVisible()
  return drawer
}

test('F05 T-10 an engineer builds a site with a router and a port, renames it and reads its history', async ({ page }) => {
  const mark = Date.now().toString(36)
  await page.goto('/inventory/resources')
  await givePassword(page, 'ines.varga')
  await giveCode(page, 'ines.varga')
  await expect(page.getByRole('heading', { level: 1, name: 'Resources' })).toBeVisible()

  let drawer = await add(page, `T10-${mark}`)
  await drawer.getByRole('button', { name: 'Show what is in it' }).click()
  await expect(page.getByText(`Nothing stands in T10-${mark} yet`)).toBeVisible()
  drawer = await add(page, `T10-S-${mark}`)
  await drawer.getByRole('button', { name: 'Show what is in it' }).click()
  drawer = await add(page, `T10-AGG-${mark}`, { kind: 'Network element', role: 'Aggregation router' })
  await drawer.getByRole('button', { name: 'Show what is in it' }).click()
  drawer = await add(page, '1', { kind: 'Port' })
  await expect(drawer.getByText(`Region=T10-${mark}/Site=T10-S-${mark}/ManagedElement=T10-AGG-${mark}/Port=1`)).toBeVisible()
  await page.keyboard.press('Escape')

  await page.getByRole('button', { name: 'Show its details' }).click()
  drawer = page.getByRole('dialog', { name: `T10-AGG-${mark}`, exact: true })
  await drawer.getByLabel('Name', { exact: true }).fill(`T10-CORE-${mark}`)
  await drawer.getByRole('button', { name: 'Save resource' }).click()
  drawer = page.getByRole('dialog', { name: `T10-CORE-${mark}`, exact: true })
  await expect(drawer.getByText('Resource saved.')).toBeVisible()
  expect(await seriousFindings(page)).toEqual([])
  await drawer.getByRole('tab', { name: 'History' }).click()
  await expect(drawer.getByRole('row', { name: `Name T10-AGG-${mark} T10-CORE-${mark}` })).toBeVisible()
  await expect(drawer.getByRole('listitem').first()).toContainText('by ines.varga')
  expect(await seriousFindings(page)).toEqual([])
  await page.keyboard.press('Escape')

  await expect(page.getByRole('heading', { level: 2, name: `T10-CORE-${mark}` })).toBeVisible()
  await page.getByRole('row', { name: 'Port' }).click()
  await expect(page.getByRole('dialog', { name: '1', exact: true }).getByText(`ManagedElement=T10-CORE-${mark}/Port=1`)).toBeVisible()
  await page.keyboard.press('Escape')
  await fitsEverywhere(page)

  await page.getByRole('link', { name: 'Import' }).click()
  const region = `Region=T10-I-${mark}`
  const upload = (...rows: string[]) => page.getByLabel('Choose file').first().setInputFiles({ name: 'network.csv', mimeType: 'text/csv', buffer: Buffer.from([COLUMNS, ...rows, ''].join('\n')) })
  const good = `${region},REGION,T10-I-${mark},,,,,installed,,,,`
  await upload(good, `${region}/Site=S,SITE,S,,,,!,installed,${region},,,`)
  await page.getByRole('button', { name: 'Check file' }).click()
  await expect(page.getByText('Checked, 1 row wrong. Nothing is changed yet.')).toBeVisible()
  await expect(page.getByRole('table', { name: 'Rows of the file' }).getByRole('row', { name: 'serial' })).toBeVisible()
  await fitsEverywhere(page)
  expect(await seriousFindings(page)).toEqual([])

  await upload(good, `${region}/Site=S,SITE,S,,,,,installed,${region},,,`)
  await page.getByRole('button', { name: 'Check file' }).click()
  await expect(page.getByText('Checked, no row is wrong. Nothing is changed yet.')).toBeVisible()
  await page.getByRole('button', { name: 'Import file' }).click()
  await page.getByRole('dialog', { name: 'Import file: network.csv' }).getByRole('button', { name: 'Import file' }).click()
  await expect(page.getByText('Imported, 2 rows are in the network.')).toBeVisible()
  await page.getByRole('link', { name: 'Resources' }).click()
  await page.getByRole('navigation', { name: 'Places' }).getByRole('button', { name: `T10-I-${mark}`, exact: true }).click()
  await expect(page.getByRole('table', { name: 'Resources' }).getByRole('row', { name: 'Site' })).toBeVisible()
  await fitsEverywhere(page)
})
