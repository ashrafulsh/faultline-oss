import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const ROOT = { ...MIRA, user: { ...MIRA.user, name: 'Platform Admin', roles: ['platform_admin'] }, tenant: null, permissions: ['tenant:manage'] }
const PETRA = { ...MIRA, permissions: ['tenant-setting:manage'] }
const OSTREL = {
  id: '22222222-2222-7222-8222-222222222222',
  slug: 'ostrel',
  name: 'Ostrel Fiber',
  zone: 'Europe/Lisbon',
  status: 'ACTIVE',
  version: 3,
  createdAt: '2027-01-01T00:00:00Z',
}
const SETTINGS = [
  { key: 'autoTicket', type: 'boolean', title: 'Open tickets on their own', help: 'Nobody asks.', value: true, standard: true, minimum: null, maximum: null, unit: null },
  { key: 'pagingHoldSeconds', type: 'integer', title: 'Hold a page for', help: 'One page.', value: 15, standard: 15, minimum: 0, maximum: 60, unit: 'seconds' },
]

function open(path: string, session: object) {
  vi.stubGlobal('fetch', signedIn(server, session))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

function tagged(content: unknown, tag: string) {
  return Promise.resolve(new Response(JSON.stringify(content), { headers: { 'content-type': 'application/json', etag: tag } }))
}

function sent(method: string) {
  return server.mock.calls
    .filter(([, options]) => options?.method === method)
    .map(([url, options]) => ({ url, headers: new Headers(options?.headers), body: JSON.parse(String(options?.body)) as unknown }))
}

function page(...items: object[]) {
  return answer(200, { items, nextCursor: null })
}

async function askedToSuspend() {
  return (await screen.findByText('Suspend operator: Ostrel Fiber')).closest<HTMLElement>('[role=dialog]') ?? document.body
}

beforeEach(() => {
  server.mockReset()
})

afterEach(cleanup)

test('a platform administrator sees every operator and suspends one with its version', async () => {
  let shown = OSTREL
  server.mockImplementation((_url, options) => {
    if (options?.method !== 'PATCH') return page(shown)
    shown = { ...OSTREL, status: 'SUSPENDED', version: 4 }
    return answer(200, shown)
  })
  open('/', ROOT)

  await userEvent.click(await screen.findByText('Ostrel Fiber'))
  const drawer = await screen.findByRole('dialog', { name: 'Ostrel Fiber' })
  expect(within(drawer).getByText('scripts/people.py admin ostrel')).toBeTruthy()
  await userEvent.click(within(drawer).getByRole('button', { name: 'Suspend operator' }))
  const question = await askedToSuspend()
  await userEvent.click(within(question).getByRole('button', { name: 'Suspend operator' }))

  expect(await within(drawer).findByRole('button', { name: 'Let operator work again' })).toBeTruthy()
  const [change] = sent('PATCH')
  expect(change?.url).toBe(`/api/inventory/v1/tenants/${OSTREL.id}`)
  expect(change?.headers.get('if-match')).toBe('"3"')
  expect(change?.body).toEqual({ status: 'SUSPENDED' })
})

test('a change that came too late says so and shows what is true now', async () => {
  let late = false
  server.mockImplementation((_url, options) => {
    if (options?.method !== 'PATCH') return page(late ? { ...OSTREL, version: 9 } : OSTREL)
    late = true
    return answer(412, { status: 412, detail: 'Somebody changed it meanwhile.' })
  })
  open(`/admin/tenants?open=${OSTREL.id}`, ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Suspend operator' }))
  const question = await askedToSuspend()
  await userEvent.click(within(question).getByRole('button', { name: 'Suspend operator' }))
  expect(await within(question).findByText('Somebody changed it meanwhile.')).toBeTruthy()
  await vi.waitFor(async () => {
    await userEvent.click(within(question).getByRole('button', { name: /Suspend operator$/ }))
    expect(sent('PATCH').at(-1)?.headers.get('if-match')).toBe('"9"')
  })
})

test('an operator that somebody else suspended first shows why nothing was changed', async () => {
  let late = false
  server.mockImplementation((_url, options) => {
    if (options?.method !== 'PATCH') return page(late ? { ...OSTREL, status: 'SUSPENDED', version: 4 } : OSTREL)
    late = true
    return answer(412, { status: 412, detail: 'Somebody changed it meanwhile.' })
  })
  open(`/admin/tenants?open=${OSTREL.id}`, ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Suspend operator' }))
  await userEvent.click(within(await askedToSuspend()).getByRole('button', { name: 'Suspend operator' }))
  expect(await screen.findByRole('button', { name: 'Let operator work again' })).toBeTruthy()
  expect(screen.getByText('The status was not changed')).toBeTruthy()
  expect(screen.getByText('Somebody changed it meanwhile.')).toBeTruthy()
})

test('a new operator is checked, sent once however often it is tried, and ends with the command for its administrator', async () => {
  let tries = 0
  server.mockImplementation((url, options) => {
    if (url === '/api/inventory/v1/zones') return answer(200, { items: ['Europe/Lisbon', 'Europe/Riga'] })
    if (options?.method !== 'POST') return page(OSTREL)
    tries += 1
    return tries === 1 ? Promise.reject(new TypeError('gone')) : answer(201, { ...OSTREL, slug: 'balt-net', name: 'Baltnet' })
  })
  open('/admin/tenants', ROOT)

  await userEvent.click(await screen.findByRole('button', { name: 'Add operator' }))
  await screen.findByLabelText('Name')
  await userEvent.click(screen.getByRole('button', { name: 'Add operator' }))
  expect(await screen.findByText('Write a name with 2 to 80 characters.')).toBeTruthy()
  expect(screen.getByText('Choose the time zone.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.type(screen.getByLabelText('Name'), 'Baltnet')
  await userEvent.type(screen.getByLabelText('Short name'), 'balt-net')
  await userEvent.type(screen.getByLabelText('Time zone'), 'riga')
  await userEvent.click(screen.getByTitle('Europe/Riga'))
  await userEvent.click(screen.getByRole('button', { name: 'Add operator' }))
  expect(await screen.findByText('The server cannot be reached. Try again in a moment.')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Add operator' }))

  expect(await screen.findByRole('heading', { level: 1, name: 'Baltnet is added' })).toBeTruthy()
  expect(screen.getByText('scripts/people.py admin balt-net')).toBeTruthy()
  const [first, second] = sent('POST')
  expect(second?.body).toEqual({ name: 'Baltnet', slug: 'balt-net', zone: 'Europe/Riga' })
  expect(second?.headers.get('idempotency-key')).toMatch(/^[0-9a-f-]{36}$/)
  expect(second?.headers.get('idempotency-key')).toBe(first?.headers.get('idempotency-key'))
  await userEvent.click(screen.getByRole('button', { name: 'Show all operators' }))
  expect(await screen.findByText('Ostrel Fiber')).toBeTruthy()
})

test('changed settings are sent with the version they were read with', async () => {
  server.mockImplementation((_url, options) => tagged({ items: SETTINGS }, options?.method === 'PUT' ? '"6"' : '"5"'))
  open('/admin/settings', PETRA)

  const hold = await screen.findByLabelText<HTMLInputElement>('Hold a page for')
  await userEvent.clear(hold)
  await userEvent.type(hold, '61')
  await userEvent.click(screen.getByRole('button', { name: 'Save settings' }))
  expect(await screen.findByText('Write a whole number from 0 to 60.')).toBeTruthy()
  expect(sent('PUT')).toEqual([])

  await userEvent.clear(hold)
  await userEvent.type(hold, '20')
  await userEvent.click(screen.getByRole('switch', { name: 'Open tickets on their own' }))
  await userEvent.click(screen.getByRole('button', { name: 'Save settings' }))
  expect(await screen.findByText('Settings saved.')).toBeTruthy()
  expect(sent('PUT')[0]?.body).toEqual({ settings: { autoTicket: false, pagingHoldSeconds: 20 } })
  expect(sent('PUT')[0]?.headers.get('if-match')).toBe('"5"')
  expect(sent('PUT')[0]?.headers.get('content-type')).toBe('application/json')
})

test('settings that somebody else changed are loaded on request and then saved', async () => {
  const newer = SETTINGS.map((setting) => (setting.key === 'pagingHoldSeconds' ? { ...setting, value: 30 } : setting))
  let reads = 0
  server.mockImplementation((_url, options) => {
    if (options?.method !== 'PUT') return tagged({ items: reads++ ? newer : SETTINGS }, reads ? `"${String(reads)}"` : '')
    return new Headers(options.headers).get('if-match') === '"1"' ? answer(412, { status: 412, detail: 'Load it again.' }) : tagged({ items: newer }, '"3"')
  })
  open('/admin/settings', PETRA)

  await userEvent.click(await screen.findByRole('switch', { name: 'Open tickets on their own' }))
  await userEvent.click(screen.getByRole('button', { name: 'Save settings' }))
  await userEvent.click(await screen.findByRole('button', { name: 'Load the newer version' }))
  await vi.waitFor(() => { expect(screen.getByLabelText<HTMLInputElement>('Hold a page for').value).toBe('30') })
  await userEvent.click(screen.getByRole('button', { name: 'Save settings' }))
  expect(await screen.findByText('Settings saved.')).toBeTruthy()
})

test('coming back to the page does not put a newer version under older values', async () => {
  let version = 5
  server.mockImplementation((_url, options) => tagged({ items: SETTINGS }, `"${String(options?.method === 'PUT' ? 9 : version++)}"`))
  open('/admin/settings', PETRA)
  await userEvent.click(await screen.findByRole('switch', { name: 'Open tickets on their own' }))

  const now = Date.now()
  const clock = vi.spyOn(Date, 'now').mockReturnValue(now + 60_000)
  fireEvent(window, new Event('visibilitychange'))
  fireEvent(document, new Event('visibilitychange'))
  await new Promise((resolve) => setTimeout(resolve, 100))
  clock.mockRestore()
  await userEvent.click(screen.getByRole('button', { name: 'Save settings' }))
  expect(await screen.findByText('Settings saved.')).toBeTruthy()
  expect(sent('PUT')[0]?.headers.get('if-match')).toBe('"5"')
})

test('a setting the server refuses shows the reason at its field', async () => {
  server.mockImplementation((_url, options) =>
    options?.method === 'PUT'
      ? answer(422, { status: 422, detail: 'Some settings were refused.', errors: [{ pointer: '/settings/autoTicket', detail: 'must be on' }] })
      : tagged({ items: SETTINGS }, '"5"'),
  )
  open('/admin/settings', PETRA)

  await userEvent.click(await screen.findByRole('button', { name: 'Save settings' }))
  expect(await screen.findByText('must be on')).toBeTruthy()
  expect(document.activeElement).toBe(screen.getByRole('switch', { name: 'Open tickets on their own' }))
})

test('a list that cannot be read says so and is read again on request', async () => {
  server.mockImplementationOnce(() => answer(403, { status: 403, detail: 'Not now.' }))
  server.mockImplementation(() => tagged({ items: SETTINGS }, '"5"'))
  open('/admin/settings', PETRA)

  expect(await screen.findByText('Not now.')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByLabelText('Hold a page for')).toBeTruthy()
})
