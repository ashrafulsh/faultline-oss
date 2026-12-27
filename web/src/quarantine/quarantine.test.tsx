import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const ADMIN = { ...MIRA, permissions: ['quarantine:manage', 'tenant:manage'] }
const ENGINE = '80001f8804aabbcc'
const EVENT = { id: 'q1', receivedAt: '2027-01-01T10:00:00Z', address: '10.9.0.7', channel: 'SNMP_TRAP', identity: `${ENGINE}/veldmark`, reason: 'UNKNOWN_USER', sample: '3081ff02' }
const OWNER = { engineId: ENGINE, tenantId: 't1', sourceId: 's1', createdAt: '2027-01-01T00:00:00Z', firstAuthenticatedAt: null }

function intake(owner: () => Promise<Response>, event: object = EVENT) {
  server.mockImplementation((url, options) => {
    const { pathname } = new URL(String(url), 'http://console')
    if (options?.method === 'DELETE') return answer(204, null)
    if (pathname.endsWith('/quarantine')) return answer(200, { items: [event], nextCursor: null })
    if (pathname.endsWith('/tenants')) return answer(200, { items: [{ id: 't1', name: 'Veldmark Telecom' }], nextCursor: null })
    return pathname.includes('engine') ? owner() : answer(404, { detail: pathname })
  })
}

async function held() {
  const found = await answer(200, OWNER)
  found.headers.set('etag', '"tag-1"')
  return found
}

function open(path: string) {
  vi.stubGlobal('fetch', signedIn(server, ADMIN))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

beforeEach(() => {
  server.mockReset()
})

afterEach(() => {
  vi.useRealTimers()
  cleanup()
})

test('an engine ID is taken from its operator with a reason and the version that was seen', async () => {
  intake(held)
  open(`/admin/quarantine?engine=0x${ENGINE.toUpperCase()}`)
  const holder = within(await screen.findByRole('region', { name: 'Holder of the engine ID' }))
  expect(await holder.findByRole('heading', { name: 'Veldmark Telecom holds this engine ID' })).toBeTruthy()
  await userEvent.click(holder.getByRole('button', { name: 'Take the engine ID away' }))

  const asked = within(await screen.findByRole('dialog', { name: 'Take the engine ID away: Veldmark Telecom' }))
  const reason = asked.getByLabelText('Reason, kept with the change')
  expect(reason.getAttribute('maxlength')).toBe('300')
  await userEvent.type(reason, 'The device was sold')
  await userEvent.click(asked.getByRole('button', { name: 'Take the engine ID away' }))

  await waitFor(() => {
    const [url, options] = server.mock.calls.find(([, { method } = {}]) => method === 'DELETE') ?? []
    const sent = new URL(String(url), 'http://console')
    expect(sent.pathname).toBe(`/api/intake/v1/engine-owners/${ENGINE}`)
    expect(sent.searchParams.get('reason')).toBe('The device was sold')
    expect(new Headers(options?.headers).get('if-match')).toBe('"tag-1"')
  })
})

test('nobody holding an engine ID is an answer and no error', async () => {
  intake(() => answer(404, { detail: 'Nobody.' }))
  open(`/admin/quarantine?engine=${ENGINE}`)

  expect(await screen.findByText('No operator holds this engine ID')).toBeTruthy()
})

test('half an engine ID is not asked for', async () => {
  intake(held)
  open('/admin/quarantine?engine=8000')

  expect(await screen.findByText('An engine ID has 10 to 64 hex digits')).toBeTruthy()
  expect(server.mock.calls.filter(([url]) => String(url).includes('engine'))).toEqual([])
})

test('a kept message shows its first bytes and who holds its engine', async () => {
  intake(held)
  open('/admin/quarantine')
  await userEvent.click(await screen.findByText('10.9.0.7'))
  const drawer = within(await screen.findByRole('dialog', { name: 'Message from 10.9.0.7' }))

  expect(await drawer.findByText('3081ff02')).toBeTruthy()
  expect(await drawer.findByRole('heading', { name: 'Veldmark Telecom holds this engine ID' })).toBeTruthy()
})

test('a kept syslog line is shown as text and not looked up as an engine', async () => {
  const line = Buffer.from('<34>1 - NR-ACC-010 - - - - up \u202E').toString('hex')
  intake(held, { ...EVENT, channel: 'SYSLOG_UDP', identity: 'NR-ACC-010', reason: 'ADDRESS_MISMATCH', sample: line })
  open('/admin/quarantine')
  await userEvent.click(await screen.findByText('10.9.0.7'))
  const drawer = within(await screen.findByRole('dialog', { name: 'Message from 10.9.0.7' }))

  expect(await drawer.findByText('<34>1 - NR-ACC-010 - - - - up <U+202E>')).toBeTruthy()
  expect(drawer.getByText('Its host name is registered at another address')).toBeTruthy()
  expect(server.mock.calls.filter(([url]) => String(url).includes('engine'))).toEqual([])
})

test('a message that comes while the page is open shows without a reload', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true })
  const kept: object[] = []
  server.mockImplementation(() => answer(200, { items: kept, nextCursor: null }))
  open('/admin/quarantine')
  expect(await screen.findByText('Nothing is in quarantine')).toBeTruthy()

  kept.push(EVENT)
  await vi.advanceTimersByTimeAsync(10_100)
  expect(await screen.findByText('10.9.0.7')).toBeTruthy()
})
