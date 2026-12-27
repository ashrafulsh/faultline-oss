import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const TESSA = { ...MIRA, permissions: ['credential:manage'] }
const FIRST = 'first made-up words'
const SECOND = 'other made-up words'

const CORE = {
  id: 'p1',
  name: 'Core routers',
  userName: 'veldmark',
  authProtocol: 'SHA_256',
  privacyProtocol: 'AES_128',
  keyExtension: 'STANDARD',
  inUse: false,
  rotation: null,
  version: 5,
  createdAt: '2027-01-01T00:00:00Z',
  updatedAt: '2027-01-01T00:00:00Z',
}
const CHANGING = { ...CORE, inUse: true, rotation: { userName: 'veldmark2', startedAt: '2027-01-01T00:00:00Z', until: '2027-01-15T00:00:00Z', sources: 3, seenSources: 1 } }

function intake(profile: object, more: Record<string, (options?: RequestInit) => Promise<Response>> = {}) {
  const answers: Record<string, (options?: RequestInit) => Promise<Response>> = {
    'GET /credential-profiles': () => answer(200, { items: [profile], nextCursor: null }),
    'GET /credential-profiles/p1': () => answer(200, profile),
    ...more,
  }
  server.mockImplementation((url, options) => {
    const { pathname } = new URL(String(url), 'http://console')
    const wanted = `${options?.method ?? 'GET'} ${pathname.replace('/api/intake/v1', '')}`
    return (answers[wanted] ?? (() => answer(404, { detail: `Nothing at ${wanted}` })))(options)
  })
}

function open(path: string) {
  vi.stubGlobal('fetch', signedIn(server, TESSA))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

function sent(method: string) {
  return server.mock.calls
    .filter(([, options]) => options?.method === method)
    .map(([url, options]) => ({ url: String(url), headers: new Headers(options?.headers), body: JSON.parse(String(options?.body ?? 'null')) as unknown }))
}

async function drawerOf() {
  return within(await screen.findByRole('dialog', { name: CORE.name }))
}

async function question(title: string) {
  return within((await screen.findByText(title)).closest<HTMLElement>('[role=dialog]') ?? document.body)
}

beforeEach(() => {
  server.mockReset()
})

afterEach(cleanup)

test('a login is added with two different passphrases', async () => {
  intake(CORE, { 'POST /credential-profiles': () => answer(201, CORE) })
  open('/admin/credentials')
  await userEvent.click(await screen.findByRole('button', { name: 'Add login' }))
  await userEvent.type(await screen.findByLabelText('Name'), 'Core routers')
  await userEvent.type(screen.getByLabelText('User name'), 'veldmark')
  await userEvent.type(screen.getByLabelText('Passphrase for signing'), FIRST)
  await userEvent.type(screen.getByLabelText('Passphrase for encryption'), FIRST)
  await userEvent.click(screen.getByRole('button', { name: 'Add login' }))
  expect(await screen.findByText('Must differ from the passphrase for signing.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.clear(screen.getByLabelText('Passphrase for encryption'))
  await userEvent.type(screen.getByLabelText('Passphrase for encryption'), SECOND)
  await userEvent.click(screen.getByRole('button', { name: 'Add login' }))
  expect(await screen.findByRole('dialog', { name: 'Core routers' })).toBeTruthy()
  expect(sent('POST').map(({ body }) => body)).toEqual([
    { name: 'Core routers', userName: 'veldmark', authProtocol: 'SHA_256', privacyProtocol: 'AES_128', keyExtension: 'STANDARD', authPassphrase: FIRST, privacyPassphrase: SECOND },
  ])
  expect(document.body.innerHTML).not.toContain(FIRST)
})

test('empty passphrases are kept and one alone is refused', async () => {
  intake(CORE, { 'PUT /credential-profiles/p1': () => answer(200, { ...CORE, version: 6 }) })
  open('/admin/credentials?open=p1&tab=change')
  const drawer = await drawerOf()
  await userEvent.type(await drawer.findByLabelText('Passphrase for signing'), FIRST)
  await userEvent.click(drawer.getByRole('button', { name: 'Save login' }))
  expect(await drawer.findByText(/^Write 8 to 64/)).toBeTruthy()
  expect(sent('PUT')).toEqual([])

  await userEvent.clear(drawer.getByLabelText('Passphrase for signing'))
  await userEvent.click(drawer.getByRole('button', { name: 'Save login' }))
  expect(await drawer.findByText('Login saved.')).toBeTruthy()
  const [put] = sent('PUT')
  expect(put?.headers.get('if-match')).toBe('"5"')
  expect(put?.body).toEqual({ name: 'Core routers', userName: 'veldmark', authProtocol: 'SHA_256', privacyProtocol: 'AES_128', keyExtension: 'STANDARD' })
})

test('of a login in use only the name changes in the form', async () => {
  const used = { ...CORE, inUse: true }
  intake(used, { 'PUT /credential-profiles/p1': () => answer(200, used) })
  open('/admin/credentials?open=p1&tab=change')
  const drawer = await drawerOf()
  await userEvent.type(await drawer.findByLabelText('Name'), ' north')
  expect(drawer.queryByLabelText('Passphrase for signing')).toBeNull()
  await userEvent.click(drawer.getByRole('button', { name: 'Save login' }))

  await waitFor(() => {
    expect(sent('PUT').map(({ body }) => body)).toEqual([
      { name: 'Core routers north', userName: 'veldmark', authProtocol: 'SHA_256', privacyProtocol: 'AES_128', keyExtension: 'STANDARD' },
    ])
  })
})

test('after somebody else changed the login the second try has the newer version', async () => {
  let version = 5
  intake(CORE, {
    'GET /credential-profiles': () => answer(200, { items: [{ ...CORE, version }], nextCursor: null }),
    'DELETE /credential-profiles/p1': () => {
      if (version === 6) return answer(204, null)
      version = 6
      return answer(412, { detail: 'Somebody changed it meanwhile.' })
    },
  })
  open('/admin/credentials?open=p1')
  const drawer = await drawerOf()
  await userEvent.click(await drawer.findByRole('button', { name: 'Remove login' }))
  const asked = await question('Remove login: Core routers')
  await userEvent.click(asked.getByRole('button', { name: 'Remove login' }))
  expect((await asked.findByRole('alert')).textContent).toContain('Somebody changed it meanwhile.')
  await userEvent.click(asked.getByRole('button', { name: /Remove login$/ }))

  await waitFor(() => {
    expect(sent('DELETE').map(({ headers }) => headers.get('if-match'))).toEqual(['"5"', '"6"'])
  })
})

test('a change of the login starts with a new user', async () => {
  intake({ ...CORE, inUse: true }, { 'POST /credential-profiles/p1/rotation': () => answer(201, CHANGING) })
  open('/admin/credentials?open=p1&tab=rotation')
  const drawer = await drawerOf()
  await userEvent.type(await drawer.findByLabelText('New user name'), 'veldmark2')
  await userEvent.type(drawer.getByLabelText('Passphrase for signing'), FIRST)
  await userEvent.type(drawer.getByLabelText('Passphrase for encryption'), SECOND)
  await userEvent.click(drawer.getByRole('button', { name: 'Start the change' }))

  await waitFor(() => {
    expect(sent('POST').map(({ body }) => body)).toEqual([{ userName: 'veldmark2', authPassphrase: FIRST, privacyPassphrase: SECOND }])
  })
})

test('devices are locked out only after their names were shown', async () => {
  let detail = 'NR-AGG-03 was not seen with the new user.'
  intake(CHANGING, {
    'DELETE /credential-profiles/p1/rotation': () =>
      sent('DELETE').some(({ url }) => url.includes('lockOut=true')) ? answer(200, CORE) : answer(409, { code: 'devices-locked-out', detail }),
  })
  open('/admin/credentials?open=p1&tab=rotation')
  const drawer = await drawerOf()
  expect(await drawer.findByText('1 of 3 sources')).toBeTruthy()
  await userEvent.click(drawer.getByRole('button', { name: 'End the change' }))
  await userEvent.click((await question('End the change: Core routers')).getByRole('button', { name: 'End the change' }))

  expect(await drawer.findByText(detail)).toBeTruthy()
  await userEvent.click(drawer.getByRole('button', { name: 'End the change anyway' }))
  const asked = await question('End the change anyway: Core routers')
  detail = 'NR-AGG-03 and NR-AGG-04 were not seen with the new user.'
  await userEvent.click(asked.getByRole('button', { name: 'End the change anyway' }))
  expect((await asked.findByRole('alert')).textContent).toContain(detail)
  const locksOut = () => sent('DELETE').map(({ url }) => new URL(url, 'http://console').searchParams.get('lockOut'))
  expect(locksOut()).toEqual(['false', 'false'])

  await userEvent.click(asked.getByRole('button', { name: /End the change anyway$/ }))
  await waitFor(() => {
    expect(locksOut()).toEqual(['false', 'false', 'false', 'true'])
  })
})
