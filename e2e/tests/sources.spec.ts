import { execFileSync } from 'node:child_process'
import { mkdirSync, readFileSync } from 'node:fs'
import { expect, test, type Page } from '@playwright/test'
import { fitsEverywhere } from './fits.ts'
import { COLUMNS, importFile } from './network.ts'
import { giveCode, givePassword, LONG_ENOUGH_FOR_TWO_CODES, NOBODY } from './people.ts'
import { Authority, sendHeartbeat, sendOverTls, sendSyslog } from './syslog.ts'

const DEVICE = 'NR-AGG-03'
const STRANGER = 'NR-AGG-04'
const TALKER = 'NR-ACC-011'
const REGISTRY_READ_MILLIS = 20_000
const WRITTEN_MILLIS = 1_500

test.use({ storageState: NOBODY })
test.setTimeout(3 * LONG_ENOUGH_FOR_TWO_CODES)

function secret(name: string) {
  return readFileSync(`${process.env['FAULTLINE_SECRETS_DIR'] ?? '../secrets'}/${name}`, 'utf8').trim()
}

function engineOf(device: string) {
  return `80007ed904${Buffer.from(device).toString('hex')}`
}

function sendTrap(device: string, trap: string) {
  execFileSync('../scripts/sim.sh', ['trap', device, trap, '1'])
}

async function open(page: Page, address: string, person: string) {
  await page.goto(address)
  await givePassword(page, person)
  await giveCode(page, person)
}

test('a tenant administrator registers a device and sees its first event arrive', async ({ page }) => {
  const mark = Date.now().toString(36)
  const login = `Core routers ${mark}`
  const element = `F08-AGG-${mark}`
  const region = `Region=F08-${mark}`
  const site = `${region}/Site=S`
  await open(page, '/inventory/import', 'ines.varga')
  await importFile(
    page,
    'router.csv',
    [
      COLUMNS,
      `${region},REGION,F08-${mark},,,,,installed,,,,`,
      `${site},SITE,S,,,,,installed,${region},,,`,
      `${site}/ManagedElement=${element},MANAGED_ELEMENT,${element},AGG_ROUTER,,,,installed,${site},,,`,
    ],
    3,
  )
  await page.context().clearCookies()

  await open(page, '/admin/credentials', 'petra.noor')
  await page.getByRole('button', { name: 'Add login' }).click()
  await page.getByLabel('Name', { exact: true }).fill(login)
  await page.getByLabel('User name').fill('fl-trap')
  await page.getByLabel('Passphrase for signing').fill(secret('snmp_trap_auth'))
  await page.getByLabel('Passphrase for encryption').fill(secret('snmp_trap_privacy'))
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add login' }).click()
  await expect(page.getByRole('dialog', { name: login, exact: true })).toContainText('Not in use')
  await fitsEverywhere(page)

  await page.goto('/admin/sources?new=yes')
  await page.getByLabel('Name', { exact: true }).fill(DEVICE)
  await page.getByLabel('Network element').fill(element)
  await page.getByText(element, { exact: true }).last().click()
  await page.getByLabel('Login of the device').click()
  await page.getByText(login, { exact: true }).last().click()
  await page.getByLabel('Engine ID').fill(`0x${engineOf(DEVICE)}`)
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add event source' }).click()
  const drawer = page.getByRole('dialog', { name: DEVICE, exact: true })
  await expect(drawer.getByText('Nothing came yet')).toBeVisible()

  await drawer.getByRole('button', { name: 'Test' }).click()
  await expect(drawer.getByText('Waiting for an event of this device')).toBeVisible()
  await expect(async () => {
    sendTrap(DEVICE, 'linkDown')
    await expect(drawer.getByText('Event received')).toBeVisible({ timeout: 4_000 })
  }).toPass({ timeout: REGISTRY_READ_MILLIS })
  await expect(drawer.getByText('Heard', { exact: true })).toBeVisible()
  await fitsEverywhere(page)

  await page.goto('/admin/credentials')
  await page.getByText(login, { exact: true }).click()
  await page.getByRole('tab', { name: 'New passphrases' }).click()
  await expect(page.getByRole('button', { name: 'Start the change' })).toBeVisible()
  await fitsEverywhere(page)

  await page.goto('/admin/sources')
  await page.getByText(DEVICE, { exact: true }).click()
  await drawer.getByRole('button', { name: 'Remove source' }).click()
  await page.getByRole('dialog', { name: `Remove source: ${DEVICE}` }).getByRole('button', { name: 'Remove source' }).click()
  await expect(drawer).toBeHidden()
  await page.goto('/admin/credentials')
  await page.getByText(login, { exact: true }).click()
  await page.getByRole('button', { name: 'Remove login' }).click()
  await page.getByRole('dialog', { name: `Remove login: ${login}` }).getByRole('button', { name: 'Remove login' }).click()
  await expect(page.getByRole('dialog', { name: login, exact: true })).toBeHidden()
  await expect(page.getByRole('row', { name: login })).toBeHidden()
})

test('a platform administrator finds the message of a device that nobody registered', async ({ page }) => {
  sendTrap(STRANGER, 'linkDown')
  await open(page, '/admin/quarantine', 'root.platform')
  await page
    .getByText(new RegExp(`^${engineOf(STRANGER)}/`))
    .first()
    .click()
  const drawer = page.getByRole('dialog', { name: /^Message from / })
  await expect(drawer.getByText('Nobody registered its engine ID')).toBeVisible()
  await expect(drawer.getByText('No operator holds this engine ID')).toBeVisible()
  await fitsEverywhere(page)
  await page.keyboard.press('Escape')

  await page.getByLabel('Who holds this engine ID?').fill(engineOf(STRANGER))
  await expect(page.getByText('No operator holds this engine ID')).toBeVisible()
  await fitsEverywhere(page)
})

test('the lines of a registered device arrive, and the same name from elsewhere is kept apart', async ({ page }) => {
  const mark = Date.now().toString(36)
  const name = `SPEAKER-${mark}`
  await open(page, '/admin/sources?new=yes', 'petra.noor')
  await page.getByLabel('Name', { exact: true }).fill(name)
  await page.getByLabel('Kind of message').click()
  await page.getByText('Syslog', { exact: true }).last().click()
  await page.getByLabel('Host name in the lines').fill(TALKER)
  await page.getByLabel('Address of the device').fill('10.211.7.10')
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add event source' }).click()
  const drawer = page.getByRole('dialog', { name, exact: true })
  await drawer.getByRole('button', { name: 'Test' }).click()
  await expect(drawer.getByText('Waiting for an event of this device')).toBeVisible()
  await expect(async () => {
    sendSyslog(TALKER, `up ${mark}`)
    await expect(drawer.getByText('Event received')).toBeVisible({ timeout: 4_000 })
  }).toPass({ timeout: REGISTRY_READ_MILLIS })
  await fitsEverywhere(page)

  await drawer.getByRole('tab', { name: 'Change' }).click()
  await drawer.getByLabel('Address of the device').fill('10.211.7.11')
  await fitsEverywhere(page)
  await drawer.getByRole('button', { name: 'Save source' }).click()
  await expect(drawer.getByText('Source saved.')).toBeVisible()

  await page.context().clearCookies()
  await open(page, '/admin/quarantine', 'root.platform')
  const kept = page.getByRole('dialog', { name: 'Message from 10.211.7.10' })
  await expect(async () => {
    sendSyslog(TALKER, `forged ${mark}`)
    await page.waitForTimeout(WRITTEN_MILLIS)
    await page.goto('/admin/quarantine')
    await page.getByText(TALKER, { exact: true }).first().click()
    await expect(kept.getByText(`forged ${mark}`)).toBeVisible({ timeout: 2_000 })
  }).toPass({ timeout: REGISTRY_READ_MILLIS, intervals: [2_000] })
  await expect(kept.getByText('Its host name is registered at another address')).toBeVisible()
  await fitsEverywhere(page)
  await page.context().clearCookies()

  await open(page, '/admin/sources', 'petra.noor')
  await page.getByText(name, { exact: true }).click()
  await drawer.getByRole('button', { name: 'Remove source' }).click()
  await page.getByRole('dialog', { name: `Remove source: ${name}` }).getByRole('button', { name: 'Remove source' }).click()
  await expect(drawer).toBeHidden()
})

test('a proven authority lets its device send over TLS', async ({ page }, { outputDir }) => {
  const mark = Date.now().toString(36)
  const title = `Access network ${mark}`
  const device = `nr-acc-012-${mark}`
  mkdirSync(outputDir, { recursive: true })
  const authority = new Authority(outputDir, title)
  await open(page, '/admin/sources?view=authorities&new=yes', 'petra.noor')
  await page.getByLabel('Name', { exact: true }).fill(title)
  await page.getByLabel('Certificate of the authority').fill(authority.certificate)
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add authority' }).click()
  const shown = page.getByRole('dialog', { name: title, exact: true })
  await expect(shown.getByText('Waits for its proof')).toBeVisible()
  await fitsEverywhere(page)
  const code = await shown.getByText(/^faultline-[0-9a-f]{32}$/).textContent()
  await shown.getByLabel('Signed certificate').fill(authority.signedFor(code ?? '').cert)
  await shown.getByRole('button', { name: 'Send proof' }).click()
  await expect(shown.getByText('Proven', { exact: true })).toBeVisible()
  await fitsEverywhere(page)

  await page.goto('/admin/sources?new=yes')
  await page.getByLabel('Name', { exact: true }).fill(device)
  await page.getByLabel('Kind of message').click()
  await page.getByText('Syslog TLS', { exact: true }).last().click()
  await page.getByLabel('Certificate authority').click()
  await page.getByText(title, { exact: true }).last().click()
  await page.getByLabel('Name in its certificate').fill(device)
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add event source' }).click()
  const drawer = page.getByRole('dialog', { name: device, exact: true })
  await drawer.getByRole('button', { name: 'Test' }).click()
  await expect(drawer.getByText('Waiting for an event of this device')).toBeVisible()
  const certificate = authority.signedFor(device)
  await expect(async () => {
    await sendOverTls(certificate, `<13>1 2027-01-01T00:00:00Z ${device} test - - - up ${mark}`)
    await expect(drawer.getByText('Event received')).toBeVisible({ timeout: 4_000 })
  }).toPass({ timeout: REGISTRY_READ_MILLIS })
  await expect(drawer.getByText('Signed', { exact: true })).toBeVisible()
  await fitsEverywhere(page)
  await drawer.getByRole('button', { name: 'Remove source' }).click()
  await page.getByRole('dialog', { name: `Remove source: ${device}` }).getByRole('button', { name: 'Remove source' }).click()
  await expect(drawer).toBeHidden()

  await page.getByRole('tab', { name: 'Certificate authorities' }).click()
  await page.getByText(title, { exact: true }).click()
  await shown.getByRole('button', { name: 'Remove authority' }).click()
  await page.getByRole('dialog', { name: `Remove authority: ${title}` }).getByRole('button', { name: 'Remove authority' }).click()
  await expect(shown).toBeHidden()
  await expect(async () => {
    await expect(sendOverTls(certificate, '<13>1 - - - - - - late')).rejects.toThrow()
  }).toPass({ timeout: REGISTRY_READ_MILLIS })
})

test('a device sends VES events with the password that is shown once', async ({ page }) => {
  const mark = Date.now().toString(36)
  const name = `CELLS-${mark}`
  await open(page, '/admin/sources?new=yes', 'petra.noor')
  await page.getByLabel('Name', { exact: true }).fill(name)
  await page.getByLabel('Kind of message').click()
  await page.getByText('VES', { exact: true }).last().click()
  await fitsEverywhere(page)
  await page.getByRole('button', { name: 'Add event source' }).click()
  const drawer = page.getByRole('dialog', { name, exact: true })
  await expect(drawer.getByText('Not made yet. Nothing is accepted before.')).toBeVisible()
  await fitsEverywhere(page)
  const address = (await drawer.getByText(/^https:\/\/.*\/eventListener\/v7$/).textContent()) ?? ''
  const user = (await drawer.getByText(/^fl[a-z0-9]{10}$/).textContent()) ?? ''

  await drawer.getByRole('button', { name: 'Make password' }).click()
  await expect(drawer.getByText('Copy the password now. It is shown only this once.')).toBeVisible()
  await fitsEverywhere(page)
  const password = (await drawer.getByText(/^[\w-]{43}$/).textContent()) ?? ''
  await drawer.getByRole('button', { name: 'Test' }).click()
  await expect(drawer.getByText('Waiting for an event of this device')).toBeVisible()
  await expect(async () => {
    expect(await sendHeartbeat(address, `${user}:${password}`, mark)).toBe(202)
  }).toPass({ timeout: REGISTRY_READ_MILLIS, intervals: [2_000] })
  await expect(drawer.getByText('Event received')).toBeVisible()

  await page.reload()
  await expect(drawer.getByText('Made. It cannot be shown again.')).toBeVisible()
  await drawer.getByRole('button', { name: 'Make new password' }).click()
  await page.getByRole('dialog', { name: `Make new password: ${name}` }).getByRole('button', { name: 'Make new password' }).click()
  await expect(drawer.getByText('Copy the password now. It is shown only this once.')).toBeVisible()
  await expect(async () => {
    expect(await sendHeartbeat(address, `${user}:${password}`, mark)).toBe(401)
  }).toPass({ timeout: REGISTRY_READ_MILLIS, intervals: [2_000] })
  await fitsEverywhere(page)

  await drawer.getByRole('button', { name: 'Remove source' }).click()
  await page.getByRole('dialog', { name: `Remove source: ${name}` }).getByRole('button', { name: 'Remove source' }).click()
  await expect(drawer).toBeHidden()
})
