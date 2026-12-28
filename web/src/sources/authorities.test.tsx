import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const DAY = 24 * 60 * 60 * 1000
const PEM = '-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----'

function inDays(days: number) {
  return new Date(Date.now() + days * DAY).toISOString()
}

const ACCESS = {
  id: 'a1',
  name: 'Access network',
  subject: 'CN=Access network,O=Veldmark',
  fingerprint: 'ab'.repeat(32),
  state: 'PENDING',
  challenge: 'faultline-0123456789abcdef',
  challengeUntil: inDays(1),
  notAfter: inDays(400),
  sources: 0,
  version: 1,
  createdAt: '2027-01-01T00:00:00Z',
  updatedAt: '2027-01-01T00:00:00Z',
}

let standing: object[]

function open(path: string, permissions = ['source:manage', 'credential:manage']) {
  vi.stubGlobal('fetch', signedIn(server, { ...MIRA, permissions }))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

function sent(method: string) {
  return server.mock.calls
    .filter(([, options]) => options?.method === method)
    .map(([url, options]) => ({ url: String(url), headers: new Headers(options?.headers), body: JSON.parse(String(options?.body ?? 'null')) as unknown }))
}

async function drawer() {
  return within(await screen.findByRole('dialog', { name: ACCESS.name }))
}

beforeEach(() => {
  standing = [ACCESS]
  server.mockReset()
  server.mockImplementation((url, options) => {
    const { pathname } = new URL(String(url), 'http://console')
    if (pathname.endsWith('/sources')) return answer(200, { items: [], nextCursor: null })
    if (!pathname.includes('/tenant-cas')) return answer(404, { detail: `Nothing at ${pathname}` })
    if (options?.method === 'DELETE') {
      standing = []
      return Promise.resolve(new Response(null, { status: 204 }))
    }
    if (pathname.endsWith('/verify')) {
      standing = [{ ...ACCESS, state: 'VERIFIED', version: 2 }]
      return answer(200, standing[0])
    }
    if (options?.method === 'POST') {
      standing = [ACCESS]
      return answer(201, ACCESS)
    }
    return answer(200, { items: standing })
  })
})

afterEach(cleanup)

test.each([
  ['Waits for its proof', {}],
  ['Code has ended', { challengeUntil: inDays(-1) }],
  ['Proven', { state: 'VERIFIED' }],
  ['Ends soon', { state: 'VERIFIED', notAfter: inDays(13) }],
  ['Certificate has ended', { state: 'VERIFIED', notAfter: inDays(-1) }],
])('the list says "%s" of an authority', async (word, change) => {
  standing = [{ ...ACCESS, ...change }]
  open('/admin/sources?view=authorities')

  expect(await screen.findByText(word)).toBeTruthy()
})

test('an authority is added and then proven with a certificate for its code', async () => {
  standing = []
  open('/admin/sources')
  await userEvent.click(await screen.findByRole('tab', { name: 'Certificate authorities' }))
  expect(await screen.findByText('No certificate authorities yet')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Add authority' }))
  await userEvent.type(await screen.findByLabelText('Name'), ACCESS.name)
  await userEvent.click(screen.getByRole('button', { name: 'Add authority' }))
  expect(await screen.findByText('Paste the whole text from BEGIN CERTIFICATE to END CERTIFICATE.')).toBeTruthy()
  expect(sent('POST')).toEqual([])
  await userEvent.type(screen.getByLabelText('Certificate of the authority'), PEM)
  await userEvent.click(screen.getByRole('button', { name: 'Add authority' }))

  const waiting = await drawer()
  expect(await waiting.findByText(ACCESS.challenge)).toBeTruthy()
  await userEvent.type(waiting.getByLabelText('Signed certificate'), PEM)
  await userEvent.click(waiting.getByRole('button', { name: 'Send proof' }))

  expect(await waiting.findByText('Proven')).toBeTruthy()
  expect(waiting.queryByText(ACCESS.challenge)).toBeNull()
  const [made, proof] = sent('POST')
  expect(made?.body).toEqual({ name: ACCESS.name, certificate: PEM })
  expect(proof?.url).toContain('/tenant-cas/a1/verify')
  expect(proof?.body).toEqual({ certificate: PEM })
  expect(proof?.headers.get('idempotency-key')).toMatch(/^[0-9a-f-]{36}$/)
})

test('who removes an authority reads how many devices it disconnects', async () => {
  standing = [{ ...ACCESS, state: 'VERIFIED', sources: 12, version: 4 }]
  open('/admin/sources?view=authorities&open=a1')
  await userEvent.click(await (await drawer()).findByRole('button', { name: 'Remove authority' }))
  const question = within((await screen.findByText(`Remove authority: ${ACCESS.name}`)).closest<HTMLElement>('[role=dialog]') ?? document.body)
  expect(question.getByText(/^12 event sources use it/)).toBeTruthy()
  await userEvent.click(question.getByRole('button', { name: 'Remove authority' }))

  expect(await screen.findByText('No certificate authorities yet')).toBeTruthy()
  expect(sent('DELETE')[0]?.headers.get('if-match')).toBe('"4"')
})

test('who may not hold credentials sees the devices only', async () => {
  open('/admin/sources?view=authorities', ['source:manage'])

  expect(await screen.findByText('No event sources yet')).toBeTruthy()
  expect(screen.queryByRole('tab')).toBeNull()
  expect(server.mock.calls.some(([url]) => String(url).includes('/tenant-cas'))).toBe(false)
})
