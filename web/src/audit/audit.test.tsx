import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const ROOT = { ...MIRA, tenant: null, permissions: ['audit:read'] }
const AUDITOR = { ...MIRA, tenant: { ...MIRA.tenant, zone: 'Europe/Copenhagen' }, permissions: ['audit:read'] }
const SUSPENDED = {
  id: '019430c2-7a00-7000-8000-00000000beef',
  at: '2027-01-16T09:00:00Z',
  actorId: 'subject-7',
  actorName: 'root.platform',
  actorAddress: '192.0.2.7',
  action: 'tenant.status-changed',
  objectType: 'tenant',
  objectId: '22222222-2222-7222-8222-222222222222',
  before: { slug: 'ostrel', status: 'ACTIVE' },
  after: { slug: 'ostrel', status: 'SUSPENDED' },
  reason: null,
  traceId: '0af7651916cd43dd8448eb211c80319c',
  seq: 1234,
}

function open(session: object, address = '/admin/audit') {
  vi.stubGlobal('fetch', signedIn(server, session))
  const router = createMemoryRouter(routes, { initialEntries: [address] })
  render(<App router={router} />)
  return router
}

function page(...items: object[]) {
  return answer(200, { items, nextCursor: null })
}

function asked() {
  return server.mock.calls.map(([url]) => (url as string).replaceAll('%3A', ':'))
}

function verdict(part: object) {
  return answer(200, { ok: true, checked: 0, firstBadSeq: null, unsealedTooLong: 0, next: null, ...part })
}

beforeEach(() => {
  server.mockReset()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

test('F04 an entry shows who changed what, before and after side by side', async () => {
  server.mockImplementation(() => page(SUSPENDED))
  open(ROOT)

  await userEvent.click(await screen.findByText('Operator status changed'))
  const drawer = await screen.findByRole('dialog', { name: 'Operator status changed' })
  expect(within(drawer).getByRole('row', { name: 'status ACTIVE SUSPENDED' }).className).toBe('fl-changed')
  expect(within(drawer).getByRole('row', { name: 'slug ostrel ostrel' }).className).toBe('')
  expect(within(drawer).getByText('root.platform')).toBeTruthy()
  expect(within(drawer).getByText('192.0.2.7')).toBeTruthy()
  expect(within(drawer).getByText('0af7651916cd43dd8448eb211c80319c')).toBeTruthy()
  expect(within(drawer).getByText('1,234')).toBeTruthy()
})

test('F04 a chain that takes longer is verified to its end and the result names all entries', async () => {
  const wishes: unknown[] = []
  server.mockImplementation((_url, options) => {
    if (options?.method !== 'POST') return page(SUSPENDED)
    wishes.push(JSON.parse(String(options.body)))
    return verdict(wishes.length === 1 ? { checked: 9000, next: 9000 } : { checked: 234 })
  })
  open(ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Verify chain' }))
  expect((await screen.findByText(/^Chain is intact/)).textContent).toBe('Chain is intact, 9,234 entries.')
  expect(wishes).toEqual([{ after: 0 }, { after: 9000 }])
})

test.each([
  [{ ok: false, checked: 99, firstBadSeq: 100 }, 'Chain is broken at number 100. The 99 entries before it are as they were written. '],
  [{ ok: false, checked: 0, firstBadSeq: 1 }, 'Chain is broken at number 1. '],
  [{ ok: false, checked: 7, unsealedTooLong: 1 }, 'Without a seal for more than a minute: 1 entry.'],
])('F04 a chain that is not whole says where: %o', async (part, text) => {
  server.mockImplementation((_url, options) => (options?.method === 'POST' ? verdict(part) : page(SUSPENDED)))
  open(ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Verify chain' }))
  expect((await screen.findByRole('alert')).textContent).toBe(text)
})

test('F04 a period is asked in the time zone of the operator and an empty one says so', async () => {
  server.mockImplementation(() => page())
  open(AUDITOR)

  expect(await screen.findByText('No entries in this period.')).toBeTruthy()
  fireEvent.change(screen.getByLabelText('From day'), { target: { value: '2027-01-15' } })
  await vi.waitFor(() => {
    expect(asked().at(-1)).toContain('from=')
  })
  fireEvent.change(screen.getByLabelText('To day'), { target: { value: '2027-01-16' } })
  await vi.waitFor(() => {
    expect(asked().at(-1)).toBe('/api/inventory/v1/audit-events?from=2027-01-14T23:00:00.000Z&to=2027-01-16T23:00:00.000Z&limit=50')
  })
  expect(await screen.findByText('No entries in this period.')).toBeTruthy()
  await userEvent.type(screen.getByLabelText('Sign-in name'), 'mira')
  expect(await screen.findByText('Nothing matches these filters')).toBeTruthy()
})

test('F04 another service shows its own entries and forgets the verdict of the first', async () => {
  server.mockImplementation((_url, options) => (options?.method === 'POST' ? verdict({ checked: 1 }) : page(SUSPENDED)))
  const router = open(ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Verify chain' }))
  expect((await screen.findByText(/^Chain is intact/)).textContent).toBe('Chain is intact, 1 entry.')
  await userEvent.click(screen.getByLabelText('Service'))
  await userEvent.click(screen.getByTitle('Fault'))
  await vi.waitFor(() => {
    expect(asked().at(-1)).toBe('/api/fault/v1/audit-events?limit=50')
  })
  expect(router.state.location.search).toBe('?service=fault')
  expect(screen.queryByText(/^Chain is intact/)).toBeNull()
})

test('F04 the entries that are shown are saved as a file, and a refusal is shown', async () => {
  let refused = true
  server.mockImplementation((url) => {
    if (!(url as string).includes('/export')) return page(SUSPENDED)
    if (refused) return answer(422, { status: 422, detail: 'These are more than 10,000 entries.' })
    return Promise.resolve(new Response('time,person', { headers: { 'content-type': 'text/csv' } }))
  })
  const saved: string[] = []
  vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: () => 'blob:entries', revokeObjectURL: () => undefined }))
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
    saved.push(`${this.download} ${this.href}`)
  })
  open(ROOT, '/admin/audit?action=tenant.created&cursor=abc')

  await userEvent.click(await screen.findByRole('button', { name: 'Save as CSV' }))
  expect(await screen.findByText('These are more than 10,000 entries.')).toBeTruthy()
  expect(saved).toEqual([])
  refused = false
  await userEvent.click(screen.getByRole('button', { name: 'Save as CSV' }))
  await vi.waitFor(() => {
    expect(saved).toEqual(['audit-inventory.csv blob:entries'])
  })
  expect(asked().at(-1)).toBe('/api/inventory/v1/audit-events/export?action=tenant.created')
})

test('F04 T-06 without the permission the page is closed', async () => {
  open(MIRA)
  expect(await screen.findByText('You may not open this page')).toBeTruthy()
  expect(server).not.toHaveBeenCalled()
})
