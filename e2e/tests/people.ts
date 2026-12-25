import { createHmac } from 'node:crypto'
import { readFileSync } from 'node:fs'
import type { Page } from '@playwright/test'

interface Login {
  password: string
  seed?: string
}

export const MIRA = 'test-results/mira.json'
export const LONG_ENOUGH_FOR_TWO_CODES = 90_000
const STEP = 30_000
export const NOBODY = { cookies: [], origins: [] }

function loginOf(person: string) {
  const folder = process.env['FAULTLINE_SECRETS_DIR'] ?? '../secrets'
  const login = (JSON.parse(readFileSync(`${folder}/people.json`, 'utf8')) as Record<string, Login>)[person]
  if (!login) throw new Error(`${person} has no login; scripts/up.sh makes one`)
  return login
}

function oneTimeCode(seed: string) {
  const counter = Buffer.alloc(8)
  counter.writeBigInt64BE(BigInt(Math.floor(Date.now() / STEP)))
  const digest = createHmac('sha1', seed).update(counter).digest()
  const number = digest.readInt32BE((digest.at(-1) ?? 0) & 15) & 0x7fffffff
  return String(number % 1_000_000).padStart(6, '0')
}

export async function givePassword(page: Page, person: string) {
  await page.getByLabel('Username').fill(person)
  await page.getByRole('textbox', { name: 'Password' }).fill(loginOf(person).password)
  await page.getByRole('button', { name: 'Sign in' }).click()
}

export async function giveCode(page: Page, person: string) {
  const seed = loginOf(person).seed ?? ''
  const field = page.getByLabel('One-time code')
  await field.fill(oneTimeCode(seed))
  await page.getByRole('button', { name: 'Sign in' }).click()
  const refused = page.getByText('Invalid authenticator code.')
  await refused.or(page.getByRole('button', { name: 'Sign out' })).waitFor()
  if (!(await refused.isVisible())) return
  await page.waitForTimeout(STEP - (Date.now() % STEP))
  await field.fill(oneTimeCode(seed))
  await page.getByRole('button', { name: 'Sign in' }).click()
}
