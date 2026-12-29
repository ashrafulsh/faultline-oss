import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const INES = { ...MIRA, permissions: ['inventory:read', 'service:read', 'inventory:write'] }
const READER = { ...MIRA, permissions: ['inventory:read', 'service:read'] }
const API = '/api/inventory/v1'

const EMERGENCY = {
  id: 'v1',
  name: 'Emergency calls Northreach',
  code: 'VLD-EMERG-NR',
  kind: 'CUSTOMER',
  criticality: 'emergency',
  state: 'designed',
  customerRef: null,
  version: 3,
  createdAt: '2027-01-01T00:00:00Z',
  updatedAt: '2027-01-01T00:00:00Z',
}
const provider = (name: string) => ({ type: 'RESOURCE', id: name, name, kind: 'MANAGED_ELEMENT' })
const NEEDS = { version: 7, groups: [{ id: 'g1', name: 'sites', minUp: 1, providers: [provider('NR-GNB-01'), provider('NR-GNB-02')] }] }

const page = (...items: object[]) => answer(200, { items, nextCursor: null })

function services(more: Record<string, () => Promise<Response>> = {}) {
  const answers: Record<string, () => Promise<Response>> = {
    'GET /services': () => page(EMERGENCY),
    'GET /services/v1': () => answer(200, EMERGENCY),
    'GET /services/v1/dependencies': () => answer(200, NEEDS),
    'GET /resources': () => page({ ...provider('NR-GNB-03'), dn: 'Region=NR/ManagedElement=NR-GNB-03', role: 'GNODEB' }, { ...provider('NR'), kind: 'REGION', dn: 'Region=NR', role: null }),
    ...more,
  }
  server.mockImplementation((url, options) => {
    const { pathname } = new URL(String(url), 'http://console')
    const wanted = `${options?.method ?? 'GET'} ${pathname.replace(API, '')}`
    return (answers[wanted] ?? (() => answer(404, { detail: `Nothing at ${wanted}` })))()
  })
}

function open(path: string, session: object = INES) {
  vi.stubGlobal('fetch', signedIn(server, session))
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(<App router={router} />)
  return router
}

function sent(method: string) {
  return server.mock.calls
    .filter(([, options]) => options?.method === method)
    .map(([url, options]) => ({ url: String(url), headers: new Headers(options?.headers), body: JSON.parse(String(options?.body ?? 'null')) as unknown }))
}

beforeEach(() => {
  server.mockReset()
})

afterEach(cleanup)

test('a reader sees what a service needs and is offered no change', async () => {
  services()
  open('/inventory/services?open=v1&tab=needs', READER)
  const drawer = await screen.findByRole('dialog', { name: EMERGENCY.name })

  const group = await within(drawer).findByRole('region', { name: 'sites' })
  expect(group.textContent).toContain('Needs 1 of 2')
  expect(within(group).getAllByRole('listitem')).toHaveLength(2)
  expect(within(drawer).queryByRole('button', { name: 'Change needs' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Add service' })).toBeNull()
})

test('needs are replaced as a whole with the version that was seen', async () => {
  services({ 'PUT /services/v1/dependencies': () => answer(200, { ...NEEDS, version: 8 }) })
  open('/inventory/services?open=v1&tab=needs')
  const drawer = await screen.findByRole('dialog', { name: EMERGENCY.name })
  await userEvent.click(await within(drawer).findByRole('button', { name: 'Change needs' }))

  await userEvent.type(within(drawer).getByRole('combobox', { name: 'Add a resource or service' }), 'NR')
  expect(await screen.findByText(/^NR-GNB-03, /)).toBeTruthy()
  expect(screen.queryByText('NR, region')).toBeNull()
  await userEvent.click(screen.getByText(/^NR-GNB-03, /))
  const least = within(drawer).getByLabelText('So many of sites have to work')
  await userEvent.clear(least)
  await userEvent.type(least, '4')
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save needs' }))
  expect((await within(drawer).findByRole('alert')).textContent).toBe('The number that has to work is between 1 and the size of the group.')
  expect(sent('PUT')).toEqual([])

  await userEvent.clear(least)
  await userEvent.type(least, '2')
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save needs' }))
  expect(await within(drawer).findByRole('button', { name: 'Change needs' })).toBeTruthy()

  const [put] = sent('PUT')
  expect(put?.headers.get('if-match')).toBe('"7"')
  expect(put?.body).toEqual({ groups: [{ name: 'sites', minUp: 2, providers: ['NR-GNB-01', 'NR-GNB-02', 'NR-GNB-03'].map((id) => ({ type: 'RESOURCE', id })) }] })
})

test('a refusal names the provider it is about', async () => {
  services({ 'PUT /services/v1/dependencies': () => answer(422, { detail: 'Some fields are not right.', errors: [{ pointer: '/groups/0/providers/1', detail: 'does not exist' }] }) })
  open('/inventory/services?open=v1&tab=needs')
  const drawer = await screen.findByRole('dialog', { name: EMERGENCY.name })
  await userEvent.click(await within(drawer).findByRole('button', { name: 'Change needs' }))
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save needs' }))

  expect(await within(drawer).findByText('NR-GNB-02: does not exist')).toBeTruthy()
})

test('needs that somebody else changed can be loaded again and are then saved', async () => {
  let isOld = true
  const newer = { version: 9, groups: [{ id: 'g2', name: 'power', minUp: 1, providers: [provider('NR-PSU-1')] }] }
  services({
    'GET /services/v1/dependencies': () => answer(200, isOld ? NEEDS : newer),
    'PUT /services/v1/dependencies': () => {
      if (!isOld) return answer(200, newer)
      isOld = false
      return answer(412, { detail: 'Somebody changed it meanwhile.' })
    },
  })
  open('/inventory/services?open=v1&tab=needs')
  const drawer = await screen.findByRole('dialog', { name: EMERGENCY.name })
  await userEvent.click(await within(drawer).findByRole('button', { name: 'Change needs' }))
  await userEvent.click(within(drawer).getByRole('button', { name: 'Take NR-GNB-02 out' }))
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save needs' }))

  await userEvent.click(await within(drawer).findByRole('button', { name: 'Load the newer version' }))
  expect(await within(drawer).findByRole('region', { name: 'power' })).toBeTruthy()
  await userEvent.click(await within(drawer).findByRole('button', { name: 'Save needs' }))
  await waitFor(() => {
    expect(sent('PUT').map(({ headers }) => headers.get('if-match'))).toEqual(['"7"', '"9"'])
  })
})

test('a service is added, checked before it leaves, and then asks what it needs', async () => {
  services({ 'POST /services': () => answer(201, EMERGENCY), 'GET /services/v1/dependencies': () => answer(200, { version: 1, groups: [] }) })
  open('/inventory/services')
  await userEvent.click(await screen.findByRole('button', { name: 'Add service' }))
  await userEvent.type(await screen.findByLabelText('Name'), 'Emergency calls Northreach')
  await userEvent.type(screen.getByLabelText('Code'), 'vld emerg')
  await userEvent.click(screen.getByRole('button', { name: 'Add service' }))
  expect(await screen.findByText('Write 3 to 40 capital letters, digits or hyphens.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  await userEvent.clear(screen.getByLabelText('Code'))
  await userEvent.type(screen.getByLabelText('Code'), 'VLD-EMERG-NR')
  fireEvent.mouseDown(screen.getByLabelText('Criticality'))
  await userEvent.click(await screen.findByText('Emergency'))
  await userEvent.click(screen.getByRole('button', { name: 'Add service' }))

  expect(await screen.findByText('Nothing is written down yet')).toBeTruthy()
  const [post] = sent('POST')
  expect(post?.body).toEqual({ name: 'Emergency calls Northreach', code: 'VLD-EMERG-NR', kind: 'CUSTOMER', criticality: 'emergency', customerRef: null })
  expect(post?.headers.get('idempotency-key')).toMatch(/^[0-9a-f-]{36}$/)
})

test('a designed service is started and can then no longer be removed', async () => {
  let now = EMERGENCY
  services({
    'GET /services': () => page(now),
    'GET /services/v1': () => answer(200, now),
    'PATCH /services/v1': () => {
      now = { ...EMERGENCY, state: 'active', version: 4 }
      return answer(200, now)
    },
  })
  open('/inventory/services?open=v1')
  const drawer = await screen.findByRole('dialog', { name: EMERGENCY.name })
  expect(await within(drawer).findByRole('button', { name: 'Remove service' })).toBeTruthy()

  await userEvent.click(within(drawer).getByRole('button', { name: 'Start service' }))

  expect(await within(drawer).findByRole('button', { name: 'Suspend service' })).toBeTruthy()
  expect(within(drawer).queryByRole('button', { name: 'Remove service' })).toBeNull()
  expect(sent('PATCH').map(({ headers, body }) => [headers.get('if-match'), body])).toEqual([['"3"', { state: 'active' }]])
})
