import { expect, type Page } from '@playwright/test'

export const COLUMNS = 'dn,kind,name,role,vendor,model,serial,lifecycle,parent_dn,mgmt_address,mgmt_port,powered_by'

export async function chooseFile(page: Page, name: string, lines: string[]) {
  await page
    .getByLabel('Choose file')
    .first()
    .setInputFiles({ name, mimeType: 'text/csv', buffer: Buffer.from([...lines, ''].join('\n')) })
}

export async function importFile(page: Page, name: string, lines: string[], rows: number) {
  await chooseFile(page, name, lines)
  await page.getByRole('button', { name: 'Check file' }).click()
  await expect(page.getByText('Checked, no row is wrong. Nothing is changed yet.')).toBeVisible()
  await page.getByRole('button', { name: 'Import file' }).click()
  await page
    .getByRole('dialog', { name: `Import file: ${name}` })
    .getByRole('button', { name: 'Import file' })
    .click()
  await expect(page.getByText(`Imported, ${String(rows)} rows are in the network.`)).toBeVisible()
}
