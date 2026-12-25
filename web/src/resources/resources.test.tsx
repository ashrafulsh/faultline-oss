import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'
import { addressFault, agentOf, nameFault, portFault, serialFault, writtenOf } from './values'
import { holderOf, kindsIn } from './words'

const server = vi.fn<typeof fetch>()
const INES = { ...MIRA, permissions: ['inventory:read', 'inventory:write'] }
const READER = { ...MIRA, permissions: ['inventory:read'] }
const API = '/api/inventory/v1'

function resource(id: string, more: object) {
  return {
    id,
    kind: 'REGION',
    role: null,
    name: 'NR',
    dn: 'Region=NR',
    parentId: null,
    siteId: null,
    elementId: null,
    lifecycle: 'installed',
    vendor: null,
    model: null,
    serial: null,
    management: null,
    planned: {},
    observed: null,
    observedAt: null,
    version: 1,
    createdAt: '2027-01-01T00:00:00Z',
    updatedAt: '2027-01-01T00:00:00Z',
    ...more,
  }
}

const REGION = resource('r1', {})
const SITE = resource('s1', { kind: 'SITE', name: 'NR-S014', dn: 'Region=NR/Site=NR-S014', parentId: 'r1' })
const ROUTER = resource('e1', {
  kind: 'MANAGED_ELEMENT',
  role: 'AGG_ROUTER',
  name: 'NR-AGG-03',
  dn: 'Region=NR/Site=NR-S014/ManagedElement=NR-AGG-03',
  parentId: 's1',
  vendor: 'Northwind',
  management: { address: '10.20.0.3', port: 161 },
  version: 4,
})
const POWER = resource('p1', { kind: 'POWER_UNIT', name: 'NR-S014-PSU-1' })

const page = (...items: object[]) => answer(200, { items, nextCursor: null })

function network(more: Record<string, () => Promise<Response>> = {}) {
  const answers: Record<string, () => Promise<Response>> = {
    'GET /resources': () => page(ROUTER, SITE),
    'GET /resources?kind=REGION': () => page(REGION),
    'GET /resources/r1/children': () => page(SITE),
    'GET /resources/s1/children': () => page(ROUTER),
    'GET /resources/r1': () => answer(200, REGION),
    'GET /resources/s1': () => answer(200, SITE),
    'GET /resources/e1': () => answer(200, ROUTER),
    'GET /resources/p1': () => answer(200, POWER),
    ...more,
  }
  server.mockImplementation((url, options) => {
    const { pathname, searchParams } = new URL(String(url), 'http://console')
    const path = `${options?.method ?? 'GET'} ${pathname.replace(API, '')}`
    const wanted = searchParams.get('kind') === 'REGION' ? `${path}?kind=REGION` : searchParams.has('asOf') ? `${path}?asOf` : path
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
    .map(([url, options]) => ({ url: String(url), headers: new Headers(options?.headers), body: options?.body }))
}

beforeEach(() => {
  server.mockReset()
})

afterEach(cleanup)

test('the tree opens a place and the list shows what stands in it', async () => {
  network()
  const router = open('/inventory/resources?kind=SITE')
  const places = await screen.findByRole('navigation', { name: 'Places' })

  await userEvent.click(await within(places).findByRole('button', { name: 'NR' }))
  await userEvent.click(await within(places).findByRole('button', { name: 'What is in NR-S014' }))

  expect(await within(places).findByRole('button', { name: 'NR-AGG-03' })).toBeTruthy()
  expect(await screen.findByRole('heading', { name: 'NR' })).toBeTruthy()
  expect(router.state.location.search).toBe('?in=r1')
  expect(within(places).getByRole('button', { name: 'NR' }).getAttribute('aria-current')).toBe('true')
})

test('an empty network says how to fill it, and a reader is not offered to add', async () => {
  network({ 'GET /resources': () => page(), 'GET /resources?kind=REGION': () => page() })
  open('/inventory/resources', READER)

  expect(await screen.findByText('No resources yet')).toBeTruthy()
  expect(screen.getByText('Import a file or load the demo network.')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Add resource' })).toBeNull()
  expect(screen.queryByRole('link', { name: 'Import' })).toBeNull()
})

test('a router is added to the chosen site and is then open', async () => {
  network({ 'POST /resources': () => answer(201, ROUTER), 'GET /resources/s1/children': () => page() })
  open('/inventory/resources?in=s1')
  await userEvent.click(await screen.findByRole('button', { name: 'Add resource' }))

  expect(await screen.findByRole('heading', { name: 'Add to NR-S014' })).toBeTruthy()
  fireEvent.mouseDown(screen.getByLabelText('Kind'))
  await userEvent.click(await screen.findByText('Network element'))
  await userEvent.type(await screen.findByLabelText('Name'), 'NR-AGG-03')
  await userEvent.type(screen.getByLabelText('Management address'), 'router.example')
  await userEvent.click(screen.getByRole('button', { name: 'Add resource' }))
  expect(await screen.findByText('Choose what the element does.')).toBeTruthy()
  expect(screen.getByText('Write an IPv4 or IPv6 address, not a name.')).toBeTruthy()
  expect(sent('POST')).toEqual([])

  fireEvent.mouseDown(screen.getByLabelText('Role'))
  await userEvent.click(await screen.findByText('Aggregation router'))
  await userEvent.clear(screen.getByLabelText('Management address'))
  await userEvent.type(screen.getByLabelText('Management address'), '10.20.0.3')
  await userEvent.click(screen.getByRole('button', { name: 'Add resource' }))

  expect(await screen.findByRole('dialog', { name: 'NR-AGG-03' })).toBeTruthy()
  const [made] = sent('POST')
  expect(JSON.parse(String(made?.body))).toEqual({ kind: 'MANAGED_ELEMENT', role: 'AGG_ROUTER', name: 'NR-AGG-03', parentId: 's1', management: { address: '10.20.0.3', port: 161 } })
  expect(made?.headers.get('idempotency-key')).toMatch(/^[0-9a-f-]{36}$/)
})

test('a new name goes out with the version that was seen, and a newer one can be loaded', async () => {
  let now = ROUTER
  network({
    'GET /resources': () => page(now),
    'GET /resources/e1': () => answer(200, now),
    'PATCH /resources/e1': () => {
      now = { ...ROUTER, name: 'NR-AGG-77', version: 5 }
      return answer(412, { detail: 'Somebody changed it meanwhile.' })
    },
  })
  open('/inventory/resources?open=e1')
  const drawer = await screen.findByRole('dialog', { name: 'NR-AGG-03' })
  const name = await within(drawer).findByLabelText('Name')
  await userEvent.clear(name)
  await userEvent.type(name, 'NR-AGG-04')
  await userEvent.clear(within(drawer).getByLabelText('Vendor'))
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save resource' }))

  await userEvent.click(await within(drawer).findByRole('button', { name: 'Load the newer version' }))
  await waitFor(() => {
    expect((within(drawer).getByLabelText('Name') as HTMLInputElement).value).toBe('NR-AGG-77')
  })
  const [change] = sent('PATCH')
  expect(change?.headers.get('if-match')).toBe('"4"')
  expect(JSON.parse(String(change?.body))).toEqual({ name: 'NR-AGG-04', vendor: null, model: null, serial: null, management: { address: '10.20.0.3', port: 161 } })
})

test('a form that was begun on an older state goes out with that state, not with the newest', async () => {
  let now = ROUTER
  network({
    'GET /resources': () => page(now),
    'GET /resources/e1': () => answer(200, now),
    'PATCH /resources/e1': () => {
      if (now !== ROUTER) return answer(412, { detail: 'Somebody changed it meanwhile.' })
      now = { ...ROUTER, lifecycle: 'pendingRemoval', version: 5 }
      return answer(200, now)
    },
  })
  open('/inventory/resources?open=e1')
  const drawer = await screen.findByRole('dialog', { name: 'NR-AGG-03' })
  await userEvent.type(await within(drawer).findByLabelText('Model'), 'X9')
  await userEvent.click(within(drawer).getByRole('button', { name: 'Plan its removal' }))
  await within(drawer).findByRole('button', { name: 'Keep it installed' })
  await userEvent.click(within(drawer).getByRole('button', { name: 'Save resource' }))

  await within(drawer).findByRole('button', { name: 'Load the newer version' })
  expect(sent('PATCH')[1]?.headers.get('if-match')).toBe('"4"')
})

test('an installed resource is first planned for removal, then removed', async () => {
  let now = ROUTER
  network({
    'GET /resources': () => page(now),
    'PATCH /resources/e1': () => {
      now = { ...ROUTER, lifecycle: 'pendingRemoval', version: 5 }
      return answer(200, now)
    },
    'DELETE /resources/e1': () => answer(409, { detail: 'Other resources stand in it or are joined to it. Remove or move them first.' }),
  })
  open('/inventory/resources?open=e1')
  const drawer = await screen.findByRole('dialog', { name: 'NR-AGG-03' })
  expect(within(drawer).queryByRole('button', { name: 'Remove resource' })).toBeNull()
  await userEvent.click(await within(drawer).findByRole('button', { name: 'Plan its removal' }))

  await userEvent.click(await within(drawer).findByRole('button', { name: 'Remove resource' }))
  const question = (await screen.findByText('Remove resource: NR-AGG-03')).closest<HTMLElement>('[role=dialog]') ?? document.body
  await userEvent.click(within(question).getByRole('button', { name: 'Remove resource' }))

  expect(await within(question).findByText(/Remove or move them first/)).toBeTruthy()
  expect(sent('DELETE')[0]?.headers.get('if-match')).toBe('"5"')
})

test('the history names what changed and shows a day of the past', async () => {
  const older = { ...ROUTER, name: 'NR-AGG-99', version: 1, vendor: 'Northwind' }
  network({
    'GET /resources/e1/history': () =>
      page(
        { resource: { ...ROUTER, version: 2 }, validFrom: '2027-01-05T10:00:00Z', validTo: null, actorName: 'ines.varga' },
        { resource: older, validFrom: '2027-01-04T10:00:00Z', validTo: '2027-01-05T10:00:00Z', actorName: null },
      ),
    'GET /resources/e1?asOf': () => answer(200, older),
  })
  open('/inventory/resources?open=e1&tab=history&history.day=2027-01-04')

  const list = await screen.findByRole('list', { name: 'Changes, newest first' })
  const [last, first] = within(list).getAllByRole('listitem')
  expect(last?.textContent).toContain('by ines.varga')
  expect(within(last ?? list).getAllByRole('row').map((row) => row.textContent)).toEqual(['FieldBeforeAfter', 'NameNR-AGG-99NR-AGG-03'])
  expect(first?.textContent).toContain('added by the system')
  expect(await screen.findByText('NR-AGG-99', { selector: 'dd' })).toBeTruthy()
  const asked = server.mock.calls.map(([url]) => new URL(String(url), 'http://console').searchParams.get('asOf')).find(Boolean)
  expect(asked).toBe('2027-01-05T00:00:00.000Z')
})

test('a relation leads to its other end, which is not on the page', async () => {
  const relation = { id: 'x1', type: 'POWERED_BY', fromId: 'e1', toId: 'p1', version: 1 }
  network({ 'GET /resources/e1/relations': () => page({ relation, other: POWER }) })
  open('/inventory/resources?open=e1&tab=relations')

  expect((await screen.findByRole('list', { name: 'Relations' })).textContent).toContain('Gets power from')
  await userEvent.click(screen.getByRole('button', { name: 'NR-S014-PSU-1' }))

  expect(await screen.findByRole('dialog', { name: 'NR-S014-PSU-1' })).toBeTruthy()
})

test('a file is checked, its wrong rows are shown first, and then it is imported', async () => {
  const progress = { id: 'i1', fileName: 'net_work.csv', mode: 'DRY_RUN', state: 'RUNNING', rows: 1000, rowsDone: 500, created: 0, updated: 0, same: 0, failed: 0, createdAt: '2027-01-01T00:00:00Z' }
  const done = { ...progress, state: 'DONE', rowsDone: 1000, created: 997, failed: 3 }
  const answers = [progress, done]
  network({
    'POST /imports': () => answer(202, { ...progress, id: sent('POST').length > 1 ? 'i2' : 'i1' }),
    'GET /imports/i1': () => answer(200, answers.length > 1 ? answers.shift() : done),
    'GET /imports/i2': () => answer(200, { ...done, id: 'i2', mode: 'APPLY', state: 'STOPPED', rowsDone: 500, created: 500 }),
    'GET /imports/i1/rows': () => page({ row: 700, dn: 'Region=A', outcome: 'ERROR', fault: { code: 'validation', column: 'serial', detail: 'A serial number has 4 to 40 letters.' } }),
    'GET /imports/i2/rows': () => page(),
  })
  open('/inventory/import')
  const file = new File(['dn,kind\n'], '_net§work.csv', { type: 'text/csv' })
  fireEvent.change(await screen.findByLabelText('Choose file', { selector: 'input' }), { target: { files: [file] } })
  await userEvent.click(screen.getByRole('button', { name: 'Check file' }))

  expect(await screen.findByRole('progressbar', { name: 'Rows done' })).toBeTruthy()
  expect(await screen.findByText('A serial number has 4 to 40 letters.', {}, { timeout: 3000 })).toBeTruthy()
  expect(server.mock.calls.some(([url]) => String(url).includes('outcome=ERROR'))).toBe(true)
  await userEvent.click(screen.getByRole('button', { name: 'Import file' }))
  const question = (await screen.findByText('Import file: net_work.csv')).closest<HTMLElement>('[role=dialog]') ?? document.body
  await userEvent.click(within(question).getByRole('button', { name: 'Import file' }))

  expect(await screen.findByText(/Stopped at a wrong row/)).toBeTruthy()
  const [check, write] = sent('POST')
  expect(check?.url).toBe(`${API}/imports?fileName=net_work.csv&mode=DRY_RUN`)
  expect(write?.url).toBe(`${API}/imports?fileName=net_work.csv&mode=APPLY`)
  expect(check?.headers.get('content-type')).toBe('text/csv')
  expect(write?.headers.get('idempotency-key')).not.toBe(check?.headers.get('idempotency-key'))
})

test('a file that is too large or empty never leaves the browser', async () => {
  network()
  open('/inventory/import')
  const field = await screen.findByLabelText('Choose file', { selector: 'input' })
  const large = new File(['x'], 'large.csv')
  Object.defineProperty(large, 'size', { value: 10 * 1024 * 1024 + 1 })

  fireEvent.change(field, { target: { files: [large] } })
  expect((await screen.findByRole('alert')).textContent).toContain('10 MiB')
  expect(screen.queryByRole('button', { name: 'Check file' })).toBeNull()
  fireEvent.change(field, { target: { files: [new File([], 'empty.csv')] } })
  expect((await screen.findByRole('alert')).textContent).toBe('The file is empty.')
})

test('the checks of the form say the same as the service', () => {
  expect(['NR-S014', 'Größe 1', 'x'.repeat(120)].map(nameFault)).toEqual([undefined, undefined, undefined])
  expect(['', '  ', 'a/b', 'a=b', 'a\u0000', 'x'.repeat(121)].every((name) => nameFault(name))).toBe(true)
  expect(['', 'AB-12', 'x'.repeat(40)].map(serialFault)).toEqual([undefined, undefined, undefined])
  expect(['abc', 'a b c d', 'x'.repeat(41)].every((serial) => serialFault(serial))).toBe(true)
  expect(['', '10.20.0.3', '2001:db8::1', '::ffff:10.0.0.1'].map(addressFault)).toEqual([undefined, undefined, undefined, undefined])
  expect(['router', '10.20.0', '10.20.0.256', '010.1.1.1', '2001:db8:::1', 'fe80::1%eth0', '10.0.0.1:161'].every((address) => addressFault(address))).toBe(true)
  expect([1, 65_535, null].map(portFault)).toEqual([undefined, undefined, undefined])
  expect([0, 65_536, 1.5, 'x'].every((port) => portFault(port))).toBe(true)
  expect(agentOf({ name: 'x', management: { address: ' 10.0.0.1 ', port: null } })).toEqual({ address: '10.0.0.1', port: 161 })
  expect(writtenOf({ name: ' a ', vendor: ' ' })).toEqual({ name: 'a', vendor: null, model: null, serial: null })
})

test('a place offers only what may stand in it', () => {
  const offered = (place?: object) => kindsIn(place as Parameters<typeof kindsIn>[0]).map(({ value }) => value)

  expect(offered()).toEqual(['REGION', 'FIBRE', 'OPTICAL_PATH', 'TUNNEL'])
  expect(offered(SITE)).toEqual(['RACK', 'POWER_UNIT', 'MANAGED_ELEMENT'])
  expect(offered(ROUTER)).toEqual(['CARD', 'PORT', 'INTERFACE'])
  expect(offered({ ...ROUTER, role: 'GNODEB' })).toEqual(['CARD', 'PORT', 'INTERFACE', 'CELL'])
  expect(offered({ ...ROUTER, kind: 'INTERFACE', role: null })).toEqual([])
})

test('each row of the whole network says where it stands', async () => {
  expect(holderOf({ dn: 'Region=NR/Site=NR-S014/ManagedElement=NR-AGG-03/Port=1=2' })).toBe('NR/NR-S014/NR-AGG-03')
  expect(holderOf({ dn: 'Region=NR' })).toBe('')
  network()
  open('/inventory/resources')

  const row = await screen.findByRole('row', { name: /NR-AGG-03/ })

  expect(row.textContent).toContain('NR/NR-S014')
  expect(screen.getByRole('columnheader', { name: 'Stands in' })).toBeTruthy()
})
