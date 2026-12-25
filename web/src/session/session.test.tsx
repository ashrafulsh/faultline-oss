import { act, cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { leave } from './leave'
import { live } from './live'
import { matrix } from './permissions'
import { answer, MIRA } from './testing'

const server = vi.fn<typeof fetch>()
const left = vi.spyOn(leave, 'to').mockImplementation(() => undefined)
const line = { id: '019430c2-7a00-7000-8000-000000000001', receivedAt: '2027-01-01T00:00:00.123Z', body: '<34>1 hello' }

const PETRA = { ...MIRA, user: { ...MIRA.user, name: 'Petra Noor', roles: ['tenant_admin'] }, permissions: ['alarm:read', 'tenant-setting:manage'] }
const ROOT = { ...MIRA, user: { ...MIRA.user, name: 'Platform Admin', roles: ['platform_admin'] }, tenant: null, permissions: ['tenant:manage'] }
const ENDED = { status: 401, code: 'unauthenticated', detail: 'Sign in first.' }

let session: () => Promise<Response>

function open(address: string) {
  history.replaceState(null, '', address)
  render(<App router={createMemoryRouter(routes, { initialEntries: [address] })} />)
}

function pass(time: number) {
  return act(() => vi.advanceTimersByTimeAsync(time))
}

beforeEach(() => {
  session = () => answer(200, MIRA)
  server.mockImplementation((url) => (url === '/api/session' ? session() : answer(200, { items: [line], nextCursor: null })))
  vi.stubGlobal('fetch', server)
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  server.mockReset()
  left.mockClear()
})

test('who is signed in and for which operator stands beside the menu, and times are shown where the network is', async () => {
  session = () => answer(200, { ...MIRA, tenant: { ...MIRA.tenant, zone: 'Europe/Copenhagen' } })
  open('/events')

  expect(await screen.findByText('Mira Holt')).toBeTruthy()
  expect(screen.getByText('Veldmark Telecom')).toBeTruthy()
  expect(await screen.findByText('2027-01-01 01:00:00 GMT+1')).toBeTruthy()
})

test('the menu shows only what the person may open', async () => {
  open('/events')
  const menu = within(await screen.findByRole('navigation', { name: 'Main' }))

  expect(menu.getByRole('link', { name: 'Events' })).toBeTruthy()
  expect(menu.queryByRole('link', { name: 'Access' })).toBeNull()
})

test('a page without its permission names the permission and asks for nothing', async () => {
  open('/admin/access')

  expect(await screen.findByRole('heading', { level: 1, name: 'No access' })).toBeTruthy()
  expect(screen.getByText('tenant-setting:manage')).toBeTruthy()
  expect(screen.queryByRole('table')).toBeNull()
})

test('the access page shows every permission of every role', async () => {
  session = () => answer(200, PETRA)
  open('/admin/access')

  expect(await screen.findByRole('table', { name: 'Permissions' })).toBeTruthy()
  expect(screen.getAllByRole('row')).toHaveLength(Object.keys(matrix).length + 1)
  expect(screen.getByRole('row', { name: 'ticket:close Own only Yes Own only – – – – –' })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'rule:approve – Not own request Not own request – Not own request – – –' })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'tenant:manage – – – – – – – Platform' })).toBeTruthy()
})

test('a platform administrator gets no page of an operator', async () => {
  session = () => answer(200, ROOT)
  open('/')

  expect(await screen.findByRole('heading', { level: 1, name: 'Operators' })).toBeTruthy()
  expect(screen.getByText('Platform')).toBeTruthy()
  expect(within(screen.getByRole('navigation')).getAllByRole('link').map((link) => link.textContent)).toEqual(['Operators'])
})

test('a person whose role has no page yet is told so', async () => {
  session = () => answer(200, { ...ROOT, permissions: ['quarantine:manage'] })
  open('/')

  expect(await screen.findByText('There is no page for your role yet')).toBeTruthy()
  expect(server).toHaveBeenCalledTimes(1)
})

test('without a session the login opens and leads back to this page', async () => {
  session = () => answer(401, ENDED)
  open('/events?open=7#newest')

  await vi.waitFor(() => { expect(left).toHaveBeenCalledWith('/login?returnTo=%2Fevents%3Fopen%3D7%23newest') })
  expect(server).toHaveBeenCalledTimes(1)
})

test('a session that ends while a page is open covers the page and does not throw it away', async () => {
  open('/events')
  expect(await screen.findByText('<34>1 hello')).toBeTruthy()

  session = () => answer(401, ENDED)
  server.mockImplementation((url) => (url === '/api/session' ? session() : answer(401, ENDED)))

  const barrier = within(await screen.findByRole('dialog', { name: 'Your session has ended' }))
  expect(barrier.getByRole('link', { name: 'Sign in again' }).getAttribute('href')).toBe('/login?returnTo=%2Fevents')
  expect(screen.getByText('<34>1 hello')).toBeTruthy()
  expect(left).not.toHaveBeenCalled()
})

test('a suspended operator is told so and can use another login', async () => {
  session = () => answer(403, { status: 403, code: 'tenant-suspended', detail: 'Ostrel Fiber is suspended.' })
  open('/events')

  expect(await screen.findByText('Ostrel Fiber is suspended.')).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Sign in as somebody else' }).getAttribute('href')).toBe('/login?returnTo=%2F')
})

test('a session that cannot be checked is no reason for a new login', async () => {
  session = () => answer(503, { status: 503, code: 'sign-in-unavailable', detail: 'The sign-in service does not answer. Try again in a moment.' })
  open('/events')

  expect(await screen.findByRole('heading', { level: 1, name: 'Sign-in is away' }, { timeout: 8_000 })).toBeTruthy()
  session = () => answer(200, MIRA)
  await userEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByText('Mira Holt')).toBeTruthy()
  expect(left).not.toHaveBeenCalled()
}, 20_000)

test('sign out sends the token of the page and leaves', async () => {
  open('/events')
  server.mockImplementation((url) => (url === '/logout' ? answer(204, null) : url === '/api/session' ? session() : answer(200, { items: [], nextCursor: null })))
  await userEvent.click(await screen.findByRole('button', { name: 'Sign out' }))

  await vi.waitFor(() => { expect(left).toHaveBeenCalledWith('/sign-in/ended') })
  const [, options] = server.mock.calls.find(([url]) => url === '/logout') ?? []
  expect(options?.method).toBe('POST')
  expect(new Headers(options?.headers).get('X-CSRF-Token')).toBe('token-of-the-page')
})

test('a sign out that did not work says so', async () => {
  open('/events')
  await screen.findByText('Mira Holt')
  server.mockImplementation((url) => (url === '/logout' ? answer(503, { status: 503, detail: 'Try again in a moment.' }) : answer(200, { items: [], nextCursor: null })))
  await userEvent.click(screen.getByRole('button', { name: 'Sign out' }))

  expect((await screen.findByRole('alert')).textContent).toBe('You are still signed in. Try again in a moment.')
  expect(left).not.toHaveBeenCalled()
})

test('two minutes before a resting session ends the person can keep it', async () => {
  session = () => answer(200, { ...MIRA, permissions: [] })
  vi.useFakeTimers({ shouldAdvanceTime: true })
  open('/')
  await screen.findByText('Mira Holt')

  await pass(27 * 60_000)
  expect(screen.queryByText(/Session ends/)).toBeNull()
  await pass(65_000)
  expect(screen.getByText('Session ends in 2 minutes, because this page was not used.')).toBeTruthy()

  await userEvent.setup({ advanceTimers: vi.advanceTimersByTime }).click(screen.getByRole('button', { name: 'Stay signed in' }))
  await pass(6_000)
  expect(screen.queryByText(/Session ends/)).toBeNull()
  expect(server).toHaveBeenCalledTimes(2)
})

test('the end of a working day cannot be moved, only announced', async () => {
  session = () => answer(200, { ...MIRA, endsInSeconds: 100 })
  vi.useFakeTimers({ shouldAdvanceTime: true })
  open('/events')
  await screen.findByText('Mira Holt')
  await pass(5_000)

  expect(screen.getByText('Session ends in 2 minutes. Save your work first.')).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Sign in again' }).getAttribute('href')).toBe('/login?returnTo=%2Fevents')
  await pass(45_000)
  expect(screen.getByText('Session ends in 1 minute. Save your work first.')).toBeTruthy()
})

test('after its time the session is not called open, and a session that ended is not asked for again', async () => {
  session = () => answer(200, { ...MIRA, permissions: [], endsInSeconds: 20 })
  vi.useFakeTimers({ shouldAdvanceTime: true })
  open('/')
  await screen.findByText('Mira Holt')
  session = () => answer(503, { status: 503, detail: 'Try again in a moment.' })
  await pass(25_000)
  expect(screen.getByText('The time of this session is over.')).toBeTruthy()

  session = () => answer(401, ENDED)
  await pass(10_000)
  expect(screen.getByRole('dialog', { name: 'Your session has ended' })).toBeTruthy()
  const asked = server.mock.calls.length
  await pass(30_000)
  expect(server).toHaveBeenCalledTimes(asked)
})

test('another person who signs in beside this page never stands over the rows of the first', async () => {
  open('/events')
  expect(await screen.findByText('<34>1 hello')).toBeTruthy()

  session = () => answer(200, { ...MIRA, user: { ...MIRA.user, id: '019430c2-7a00-7000-8000-00000000a002', name: 'Dario Pinho' }, tenant: { ...MIRA.tenant, id: '22222222-2222-7222-8222-222222222222', name: 'Ostrel Fiber' }, csrfToken: 'second' })
  server.mockImplementation((url) => (url === '/api/session' ? session() : new Promise(() => undefined)))
  const beside = new BroadcastChannel('faultline-session')
  beside.postMessage('changed')

  expect(await screen.findByText('Dario Pinho')).toBeTruthy()
  expect(screen.queryByText('<34>1 hello')).toBeNull()
  expect(live.csrfToken).toBe('second')
  beside.close()
})

test('a page that the browser kept from before is loaded again', async () => {
  const again = vi.spyOn(leave, 'again').mockImplementation(() => undefined)
  open('/events')
  await screen.findByText('Mira Holt')

  dispatchEvent(new PageTransitionEvent('pageshow', { persisted: false }))
  expect(again).not.toHaveBeenCalled()
  dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))
  expect(again).toHaveBeenCalledTimes(1)
})

test.each([
  ['/sign-in/ended', 'You are signed out', 'Sign in', '/login?returnTo=%2F'],
  ['/sign-in/away?returnTo=%2Fevents', 'Sign-in is away', 'Try again', '/login?returnTo=%2Fevents'],
  ['/sign-in/limited?returnTo=%2Fevents', 'Too many sign-ins', 'Try again', '/login?returnTo=%2Fevents'],
  ['/sign-in/failed', 'Sign-in did not work', 'Try again', '/login?returnTo=%2F'],
  ['/sign-in/anything', 'Page not found', 'Open Faultline', '/'],
])('%s says "%s" without asking for a session', async (address, title, action, target) => {
  open(address)

  expect(await screen.findByRole('heading', { level: 1, name: title })).toBeTruthy()
  expect(screen.getByRole('link', { name: action }).getAttribute('href')).toBe(target)
  expect(server).not.toHaveBeenCalled()
})

test('a read carries no token of the page', async () => {
  open('/events')
  await screen.findByText('<34>1 hello')

  expect(live.csrfToken).toBe('token-of-the-page')
  for (const [, options] of server.mock.calls) expect(new Headers(options?.headers).has('X-CSRF-Token')).toBe(false)
})
