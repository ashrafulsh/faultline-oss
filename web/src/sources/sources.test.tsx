import { focusManager } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const PETRA = { ...MIRA, permissions: ['inventory:read', 'source:manage'] }

const AGG = {
  id: 's1',
  name: 'NR-AGG-03',
  channel: 'SNMP_TRAP',
  profileId: 'p1',
  pollProfileId: 'p9',
  elementId: 'e1',
  engineId: '80001f8804aabbcc',
  informEngineId: null,
  v2cAddress: null,
  syslog: null,
  tls: null,
  ves: null,
  trust: 'HIGH',
  enabled: true,
  expectedIntervalSeconds: 300,
  users: [{ generation: 'CURRENT', userName: 'veldmark', seenAt: null }],
  lastEventAt: null,
  eventsPerMinute: 0,
  lastRejection: null,
  clockSuspect: false,
  version: 3,
  createdAt: '2027-01-01T00:00:00Z',
  updatedAt: '2027-01-01T00:00:00Z',
}
const ELEMENT = { id: 'e1', name: 'NR-AGG-03 router', kind: 'MANAGED_ELEMENT', dn: 'ManagedElement=NR-AGG-03', role: 'AGGREGATION' }

const page = (...items: object[]) => answer(200, { items, nextCursor: null })

function intake(more: Record<string, () => Promise<Response>> = {}) {
  const answers: Record<string, () => Promise<Response>> = {
    'GET /intake/v1/sources': () => page(AGG),
    'GET /intake/v1/sources/s1': () => answer(200, AGG),
    'GET /intake/v1/source-profiles': () => page({ id: 'p1', name: 'Core routers' }),
    'GET /inventory/v1/resources': () => page(ELEMENT),
    'GET /inventory/v1/resources/e1': () => answer(200, ELEMENT),
    ...more,
  }
  server.mockImplementation((url, options) => {
    const { pathname } = new URL(String(url), 'http://console')
    const wanted = `${options?.method ?? 'GET'} ${pathname.replace('/api', '')}`
    return (answers[wanted] ?? (() => answer(404, { detail: `Nothing at ${wanted}` })))()
  })
}

function open(path: string) {
  vi.stubGlobal('fetch', signedIn(server, PETRA))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

function sent(method: string) {
  return server.mock.calls
    .filter(([, options]) => options?.method === method)
    .map(([url, options]) => ({ url: String(url), headers: new Headers(options?.headers), body: JSON.parse(String(options?.body ?? 'null')) as unknown }))
}

async function drawerOf(name = AGG.name) {
  return within(await screen.findByRole('dialog', { name }))
}

async function question(title: string) {
  return within((await screen.findByText(title)).closest<HTMLElement>('[role=dialog]') ?? document.body)
}

beforeEach(() => {
  server.mockReset()
})

afterEach(() => {
  vi.useRealTimers()
  focusManager.setFocused(undefined)
  cleanup()
})

test.each([
  ['Nothing came yet', {}],
  ['Heard', { lastEventAt: '2027-01-01T10:00:00Z' }],
  ['Last one rejected', { lastRejection: { at: '2027-01-01T10:00:00Z', reason: 'BAD_DIGEST' } }],
  ['Last one rejected', { lastEventAt: '2027-01-01T09:00:00Z', lastRejection: { at: '2027-01-01T10:00:00Z', reason: 'BAD_DIGEST' } }],
  ['Heard', { lastEventAt: '2027-01-01T11:00:00Z', lastRejection: { at: '2027-01-01T10:00:00Z', reason: 'BAD_DIGEST' } }],
  ['Clock was reset?', { clockSuspect: true, lastRejection: { at: '2027-01-01T10:00:00Z', reason: 'NOT_IN_WINDOW' } }],
  ['Switched off', { enabled: false, clockSuspect: true }],
])('the list says "%s" of a source', async (word, change) => {
  intake({ 'GET /intake/v1/sources': () => page({ ...AGG, ...change }) })
  open('/admin/sources')

  expect(await screen.findByText(word)).toBeTruthy()
})

test('the test waits for a new event and says when it came', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true })
  let now: object = { ...AGG, lastEventAt: '2027-01-01T09:00:00Z' }
  intake({ 'GET /intake/v1/sources/s1': () => answer(200, now) })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf()

  fireEvent.click(await drawer.findByRole('button', { name: 'Test' }))
  expect(await drawer.findByText('Waiting for an event of this device')).toBeTruthy()
  expect(drawer.queryByText('Event received')).toBeNull()

  now = { ...AGG, lastEventAt: '2027-01-01T10:00:00Z' }
  await vi.advanceTimersByTimeAsync(2_100)
  expect(await drawer.findByText('Event received')).toBeTruthy()
})

test('the test says why a message was rejected and gives up after a minute', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true })
  let now: object = AGG
  intake({ 'GET /intake/v1/sources/s1': () => answer(200, now) })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf()
  fireEvent.click(await drawer.findByRole('button', { name: 'Test' }))
  await drawer.findByText('Waiting for an event of this device')

  now = { ...AGG, lastRejection: { at: '2027-01-01T10:00:00Z', reason: 'BAD_DIGEST' } }
  await vi.advanceTimersByTimeAsync(2_100)
  await waitFor(() => {
    expect(within(drawer.getByRole('region', { name: 'Test' })).getByText(/It was not signed as its login demands/)).toBeTruthy()
  })

  await vi.advanceTimersByTimeAsync(60_000)
  expect(await drawer.findByText('Nothing was accepted within a minute')).toBeTruthy()
  expect(drawer.queryByText(/Look at the address and port/)).toBeNull()
  const asked = server.mock.calls.length
  await vi.advanceTimersByTimeAsync(5_000)
  expect(server.mock.calls.slice(asked).filter(([url]) => String(url).includes('/sources/s1'))).toEqual([])
})

test('an event of the last moment is still found while the page was hidden', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true })
  let now: object = AGG
  intake({ 'GET /intake/v1/sources/s1': () => answer(200, now) })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf()
  fireEvent.click(await drawer.findByRole('button', { name: 'Test' }))
  await drawer.findByText('Waiting for an event of this device')

  focusManager.setFocused(false)
  now = { ...AGG, lastEventAt: '2027-01-01T10:00:00Z' }
  await vi.advanceTimersByTimeAsync(61_000)
  expect(await drawer.findByText('Event received')).toBeTruthy()
  expect(drawer.getByText('Heard')).toBeTruthy()
  expect(drawer.queryByText('Nothing came yet')).toBeNull()
})

test('a source of informs shows its made user and the engine ID of Faultline', async () => {
  const informs = {
    ...AGG,
    channel: 'SNMP_INFORM',
    engineId: null,
    informEngineId: '80001f8804f00d',
    users: [
      { generation: 'CURRENT', userName: 'fl-old-user', seenAt: '2027-01-01T10:00:00Z' },
      { generation: 'NEXT', userName: 'fl-new-user', seenAt: null },
    ],
  }
  intake({ 'GET /intake/v1/sources': () => page(informs), 'GET /intake/v1/sources/s1': () => answer(200, informs) })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf()

  expect(await drawer.findByText('80001f8804f00d')).toBeTruthy()
  const users = within(drawer.getByRole('region', { name: 'Users of the device' })).getAllByRole('listitem')
  expect(users.map(({ textContent }) => textContent)).toEqual([expect.stringMatching(/Old user .*fl-old-user/), expect.stringMatching(/New user .*fl-new-user.*Not yet/)])
  expect(drawer.queryByRole('button', { name: 'Reset engine time' })).toBeNull()
})

test('the engine time is reset only after the warning', async () => {
  intake({ 'POST /intake/v1/sources/s1/reset-engine-time': () => answer(204, null) })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf()
  await userEvent.click(await drawer.findByRole('button', { name: 'Reset engine time' }))
  const asked = await question('Reset engine time: NR-AGG-03')
  expect(asked.getByText(/Recorded old messages of this device could be accepted once\./)).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.click(asked.getByRole('button', { name: 'Reset engine time' }))
  await waitFor(() => {
    expect(sent('POST').map(({ url }) => url)).toEqual(['/api/intake/v1/sources/s1/reset-engine-time'])
  })
})

test('a source is added with its engine ID as people write it', async () => {
  intake({ 'POST /intake/v1/sources': () => answer(201, AGG) })
  open('/admin/sources')
  await userEvent.click(await screen.findByRole('button', { name: 'Add event source' }))
  await userEvent.type(await screen.findByLabelText('Name'), 'NR AGG')
  await userEvent.type(screen.getByLabelText('Engine ID'), '0x80:00:1F')
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))
  expect(await screen.findByText(/^Write 1 to 64 letters/)).toBeTruthy()
  expect(await screen.findByText('An engine ID has 10 to 64 hex digits, two for each byte.')).toBeTruthy()
  expect(await screen.findByText('A device with an engine ID needs a login.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.clear(screen.getByLabelText('Name'))
  await userEvent.type(screen.getByLabelText('Name'), 'NR-AGG-03')
  await userEvent.type(screen.getByLabelText('Engine ID'), ':88:04:AA:BB:CC')
  fireEvent.mouseDown(screen.getByLabelText('Login of the device'))
  await userEvent.click(await screen.findByText('Core routers'))
  fireEvent.mouseDown(screen.getByLabelText('Network element'))
  await userEvent.click(await screen.findByText('NR-AGG-03 router'))
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))

  expect(await screen.findByRole('dialog', { name: 'NR-AGG-03' })).toBeTruthy()
  const [post] = sent('POST')
  expect(post?.body).toEqual({
    name: 'NR-AGG-03',
    channel: 'SNMP_TRAP',
    profileId: 'p1',
    pollProfileId: null,
    elementId: 'e1',
    engineId: '80001f8804aabbcc',
    v2cAddress: null,
    v2cCommunity: null,
    syslog: null,
    tls: null,
    enabled: true,
    expectedIntervalSeconds: null,
  })
  expect(post?.headers.get('idempotency-key')).toMatch(/^[0-9a-f-]{36}$/)
})

test('a change keeps what the form does not show', async () => {
  intake({ 'PUT /intake/v1/sources/s1': () => answer(200, { ...AGG, version: 4 }) })
  open('/admin/sources?open=s1&tab=change')
  const drawer = await drawerOf()
  expect(await drawer.findByText('NR-AGG-03 router')).toBeTruthy()
  await userEvent.click(drawer.getByRole('switch', { name: 'Accept its events' }))
  await userEvent.click(drawer.getByRole('button', { name: 'Save source' }))

  expect(await drawer.findByText('Source saved.')).toBeTruthy()
  const [put] = sent('PUT')
  expect(put?.headers.get('if-match')).toBe('"3"')
  expect(put?.body).toEqual({
    name: 'NR-AGG-03',
    channel: 'SNMP_TRAP',
    profileId: 'p1',
    pollProfileId: 'p9',
    elementId: 'e1',
    engineId: '80001f8804aabbcc',
    v2cAddress: null,
    v2cCommunity: null,
    syslog: null,
    tls: null,
    enabled: false,
    expectedIntervalSeconds: 300,
  })
})

test('a syslog source is added with its host name and address and nothing of SNMP', async () => {
  const wanted = { host: 'nr-acc-010', address: '10.211.7.10', zone: 'UTC' }
  const made = { ...AGG, channel: 'SYSLOG_UDP', profileId: null, engineId: null, users: [], trust: 'LOW', syslog: wanted }
  intake({ 'POST /intake/v1/sources': () => answer(201, made), 'GET /intake/v1/sources/s1': () => answer(200, made) })
  open('/admin/sources?new=yes')
  await userEvent.type(await screen.findByLabelText('Name'), 'NR-ACC-010')
  await userEvent.type(screen.getByLabelText('Address for version 2c'), '10.0.0.1')
  fireEvent.mouseDown(screen.getByLabelText('Kind of message'))
  await userEvent.click(await screen.findByText('Syslog'))
  expect(screen.queryByLabelText('Login of the device')).toBeNull()

  await userEvent.type(screen.getByLabelText('Host name in the lines'), 'nr acc')
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))
  expect(await screen.findByText(/^Write 1 to 253 letters/)).toBeTruthy()
  expect(await screen.findByText('Write the address that the lines come from.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.clear(screen.getByLabelText('Host name in the lines'))
  await userEvent.type(screen.getByLabelText('Host name in the lines'), 'nr-acc-010')
  await userEvent.type(screen.getByLabelText('Address of the device'), '10.211.7.10')
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))

  const drawer = await drawerOf()
  expect(await drawer.findByText('nr-acc-010')).toBeTruthy()
  expect(sent('POST')[0]?.body).toEqual({
    name: 'NR-ACC-010',
    channel: 'SYSLOG_UDP',
    profileId: null,
    pollProfileId: null,
    elementId: null,
    engineId: null,
    v2cAddress: null,
    v2cCommunity: null,
    syslog: wanted,
    tls: null,
    enabled: true,
    expectedIntervalSeconds: null,
  })
})

test('an address that is not of the operator is refused at its field', async () => {
  const detail = 'This address is outside the ranges that the platform gave you.'
  const syslog = { host: 'nr-acc-010', address: '10.211.7.10', zone: 'Europe/Lisbon' }
  const standing = { ...AGG, channel: 'SYSLOG_UDP', profileId: null, pollProfileId: null, engineId: null, users: [], syslog }
  intake({
    'GET /intake/v1/sources': () => page(standing),
    'GET /intake/v1/sources/s1': () => answer(200, standing),
    'PUT /intake/v1/sources/s1': () => answer(422, { detail: 'Not saved.', errors: [{ pointer: '/syslog/address', detail }] }),
  })
  open('/admin/sources?open=s1&tab=change')
  const drawer = await drawerOf()
  await userEvent.click(await drawer.findByRole('button', { name: 'Save source' }))

  await waitFor(() => {
    expect(drawer.getByLabelText('Address of the device').closest('.ant-form-item')?.textContent).toContain(detail)
  })
  expect(sent('PUT')[0]?.body).toMatchObject({ syslog })
})

test('a source over TLS is added with its authority and the name in its certificate', async () => {
  const wanted = { authorityId: 'a1', commonName: 'NR-ACC-010.example', zone: 'UTC' }
  const made = { ...AGG, channel: 'SYSLOG_TLS', profileId: null, engineId: null, users: [], tls: wanted }
  intake({
    'GET /intake/v1/source-authorities': () => answer(200, { items: [{ id: 'a1', name: 'Access network' }] }),
    'POST /intake/v1/sources': () => answer(201, made),
    'GET /intake/v1/sources/s1': () => answer(200, made),
  })
  open('/admin/sources?new=yes')
  await userEvent.type(await screen.findByLabelText('Name'), 'NR-ACC-010')
  fireEvent.mouseDown(screen.getByLabelText('Kind of message'))
  expect(screen.getByText(/A trap is sent once/)).toBeTruthy()
  await userEvent.click(await screen.findByText('Syslog TLS'))
  expect(screen.queryByText(/A trap is sent once/)).toBeNull()
  expect(screen.getByText(/a certificate shows which device sends/)).toBeTruthy()
  expect(screen.queryByLabelText('Login of the device')).toBeNull()
  expect(screen.queryByLabelText('Host name in the lines')).toBeNull()

  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))
  expect(await screen.findByText('Choose the authority that signed the certificate of the device.')).toBeTruthy()
  expect(await screen.findByText('Write the common name, 1 to 64 characters.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  fireEvent.mouseDown(screen.getByLabelText('Certificate authority'))
  await userEvent.click(await screen.findByText('Access network'))
  await userEvent.type(screen.getByLabelText('Name in its certificate'), wanted.commonName)
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))

  const drawer = await drawerOf()
  expect(await drawer.findByText(wanted.commonName)).toBeTruthy()
  expect(await drawer.findByText('Access network')).toBeTruthy()
  expect(sent('POST')[0]?.body).toMatchObject({ channel: 'SYSLOG_TLS', profileId: null, engineId: null, v2cAddress: null, syslog: null, tls: wanted })
})

test('a source whose authority was removed says so', async () => {
  const standing = { ...AGG, channel: 'SYSLOG_TLS', profileId: null, engineId: null, users: [], tls: { authorityId: 'a9', commonName: 'nr-acc-010', zone: 'UTC' } }
  intake({
    'GET /intake/v1/source-authorities': () => answer(200, { items: [] }),
    'GET /intake/v1/sources': () => page(standing),
    'GET /intake/v1/sources/s1': () => answer(200, standing),
  })
  open('/admin/sources?open=s1')

  expect(await (await drawerOf()).findByText('Removed. Nothing is accepted until another one is chosen.')).toBeTruthy()
})

const VES = { url: 'https://faultline.example:21102/eventListener/v7', userName: 'flinvented00', hasSecret: false }
const GNB = { ...AGG, name: 'NR-GNB-031', channel: 'VES', profileId: null, pollProfileId: null, engineId: null, users: [], ves: VES }

test('a VES source is added and its password is shown once', async () => {
  let now: object = GNB
  intake({
    'POST /intake/v1/sources': () => answer(201, GNB),
    'GET /intake/v1/sources': () => page(now),
    'GET /intake/v1/sources/s1': () => answer(200, now),
    'PUT /intake/v1/sources/s1/ves-secret': () => {
      now = { ...GNB, version: 4, ves: { ...VES, hasSecret: true } }
      return answer(200, { userName: VES.userName, secret: 'invented-password' })
    },
  })
  open('/admin/sources?new=yes')
  await userEvent.type(await screen.findByLabelText('Name'), 'NR-GNB-031')
  fireEvent.mouseDown(screen.getByLabelText('Kind of message'))
  await userEvent.click(await screen.findByText('VES'))
  expect(screen.getByText(/JSON events over HTTPS/)).toBeTruthy()
  expect(screen.queryByLabelText('Login of the device')).toBeNull()
  await userEvent.click(screen.getByRole('button', { name: 'Add event source' }))

  const drawer = await drawerOf('NR-GNB-031')
  expect(sent('POST')[0]?.body).toMatchObject({ channel: 'VES', profileId: null, engineId: null, v2cAddress: null, syslog: null, tls: null })
  expect(await drawer.findByText(VES.url)).toBeTruthy()
  expect(drawer.getByText(VES.userName)).toBeTruthy()
  expect(drawer.getByText('Not made yet. Nothing is accepted before.')).toBeTruthy()

  await userEvent.click(drawer.getByRole('button', { name: 'Make password' }))
  expect(await drawer.findByText('invented-password')).toBeTruthy()
  expect(drawer.getByText('Copy the password now. It is shown only this once.')).toBeTruthy()
  expect(await drawer.findByRole('button', { name: 'Make new password' })).toBeTruthy()
  expect(sent('PUT').map(({ headers }) => headers.get('if-match'))).toEqual(['"3"'])

  cleanup()
  open('/admin/sources?open=s1')
  const again = await drawerOf('NR-GNB-031')
  expect(await again.findByText('Made. It cannot be shown again.')).toBeTruthy()
  expect(again.queryByText('invented-password')).toBeNull()
})

test('a new password ends the old one only after the warning', async () => {
  const standing = { ...GNB, ves: { ...VES, hasSecret: true } }
  intake({
    'GET /intake/v1/sources': () => page(standing),
    'GET /intake/v1/sources/s1': () => answer(200, standing),
    'PUT /intake/v1/sources/s1/ves-secret': () => answer(200, { userName: VES.userName, secret: 'second-password' }),
  })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf('NR-GNB-031')
  await userEvent.click(await drawer.findByRole('button', { name: 'Make new password' }))
  const asked = await question('Make new password: NR-GNB-031')
  expect(asked.getByText(/The password that the device uses now ends at once/)).toBeTruthy()
  expect(sent('PUT')).toEqual([])

  await userEvent.click(asked.getByRole('button', { name: 'Make new password' }))
  expect(await drawer.findByText('second-password')).toBeTruthy()
})

test('a password that could not be made says why', async () => {
  intake({
    'GET /intake/v1/sources': () => page(GNB),
    'GET /intake/v1/sources/s1': () => answer(200, GNB),
    'PUT /intake/v1/sources/s1/ves-secret': () => answer(412, { detail: 'Somebody changed it meanwhile.' }),
  })
  open('/admin/sources?open=s1')
  const drawer = await drawerOf('NR-GNB-031')
  await userEvent.click(await drawer.findByRole('button', { name: 'Make password' }))

  expect(await drawer.findByText('No password was made')).toBeTruthy()
  expect(drawer.getByText('Somebody changed it meanwhile.')).toBeTruthy()
})
