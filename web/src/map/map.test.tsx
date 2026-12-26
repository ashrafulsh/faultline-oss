import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import cytoscape from 'cytoscape'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'

const drawn: cytoscape.Core[] = []

vi.mock('cytoscape', async (original) => {
  const { default: real } = await original<{ default: typeof cytoscape }>()
  return {
    default: ({ container, ...options }: cytoscape.CytoscapeOptions) => {
      expect(container).toBeInstanceOf(HTMLElement)
      const made = real({ ...options, headless: true, styleEnabled: true })
      drawn.push(made)
      return made
    },
  }
})

const server = vi.fn<typeof fetch>()
const READER = { ...MIRA, permissions: ['inventory:read'] }
const node = (name: string, role: string | null, x = 0) => ({ id: name.toLowerCase(), name, role, elements: 1, x, y: 0 })
const MAP = {
  region: 'NR',
  level: 'element',
  grouped: false,
  nodes: [node('NR-CR-01', 'CORE_ROUTER'), node('NR-AGG-03', 'AGG_ROUTER', 100), node('NR-AGG-04', 'AGG_ROUTER', -100), node('NR-GNB-01', 'GNODEB', 200), node('NR-OLT-01', 'OLT', 220)],
  links: [
    { from: 'nr-agg-03', to: 'nr-cr-01' },
    { from: 'nr-agg-03', to: 'nr-agg-04' },
    { from: 'nr-gnb-01', to: 'nr-agg-03' },
  ],
}
const CARRIED = {
  root: { type: 'RESOURCE', id: 'nr-agg-03' },
  direction: 'downstream',
  depth: 4,
  nodes: [
    { type: 'RESOURCE', id: 'nr-agg-03', name: 'NR-AGG-03', kind: 'MANAGED_ELEMENT', distance: 0 },
    { type: 'SERVICE', id: 'v1', name: 'Emergency calls Northreach', kind: 'CUSTOMER', distance: 2 },
  ],
  edges: [],
  truncated: false,
}

function open(path: string, map: object = MAP) {
  server.mockImplementation((url) => {
    const { pathname, searchParams } = new URL(String(url), 'http://console')
    if (pathname.endsWith('/resources')) return answer(200, { items: ['NR', 'VM'].map((name) => ({ id: name, kind: 'REGION', name })), nextCursor: null })
    if (pathname.endsWith('/topology/map')) return answer(200, { ...map, region: searchParams.get('region') })
    if (pathname.includes('/topology/RESOURCE/')) return answer(200, CARRIED)
    return answer(404, { detail: `Nothing at ${pathname}` })
  })
  vi.stubGlobal('fetch', signedIn(server, READER))
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(<App router={router} />)
  return router
}

beforeEach(() => {
  server.mockReset()
  drawn.length = 0
})

afterEach(cleanup)

test('a tap on an element opens its neighbours and the services on it', async () => {
  const router = open('/noc/map')
  expect(await screen.findByRole('img', { name: /^Map of NR/ })).toBeTruthy()
  await waitFor(() => {
    expect(drawn).toHaveLength(1)
  })
  const map = drawn[0]

  act(() => {
    map?.getElementById('nr-agg-03').emit('tap')
  })

  const panel = await screen.findByRole('complementary', { name: 'NR-AGG-03' })
  expect(within(within(panel).getByRole('region', { name: 'Towards the core' })).getByRole('button').textContent).toBe('NR-CR-01')
  expect(within(within(panel).getByRole('region', { name: 'Beside it' })).getByRole('button').textContent).toBe('NR-AGG-04')
  expect(within(within(panel).getByRole('region', { name: 'Further out' })).getByRole('button').textContent).toBe('NR-GNB-01')
  expect((await within(panel).findByRole('link', { name: 'Emergency calls Northreach' })).getAttribute('href')).toBe('/inventory/services?open=v1')
  expect(map?.elements('.near').nodes()).toHaveLength(4)
  expect(map?.elements('.far').map((part) => part.id())).toEqual(['nr-olt-01'])
  expect(drawn).toHaveLength(1)

  expect(document.activeElement?.textContent).toBe('NR-AGG-03')

  act(() => {
    map?.emit('tap')
  })
  await waitFor(() => {
    expect(screen.queryByRole('complementary', { name: 'NR-AGG-03' })).toBeNull()
  })
  expect(router.state.location.search).toBe('')
  expect(map?.elements('.far')).toHaveLength(0)
})

test('the table shows the same elements with the same neighbours', async () => {
  open('/noc/map')
  await userEvent.click(await screen.findByRole('button', { name: 'Show as table' }))

  const row = await screen.findByRole('row', { name: /^NR-AGG-03/ })
  expect(row.textContent).toContain('NR-CR-01, NR-AGG-04, NR-GNB-01')
  await userEvent.click(within(row).getByText('NR-AGG-03'))
  const drawer = await screen.findByRole('dialog')
  expect(within(drawer).getByText('NR-AGG-03')).toBeTruthy()
  expect(within(drawer).getByRole('region', { name: 'Further out' }).textContent).toContain('NR-GNB-01')
})

test('an element is found by its name without the mouse on the picture', async () => {
  const router = open('/noc/map?region=VM')
  await userEvent.type(await screen.findByRole('combobox', { name: 'Find on the map' }), 'GNB')
  await userEvent.click(await screen.findByText('NR-GNB-01'))

  expect(await screen.findByRole('complementary', { name: 'NR-GNB-01' })).toBeTruthy()
  expect(router.state.location.search).toBe('?region=VM&open=nr-gnb-01')
})

test('a region that is too large says that its sites are shown', async () => {
  open('/noc/map', { ...MAP, level: 'site', grouped: true, nodes: [{ ...node('NR-S014', 'AGG_ROUTER'), elements: 5 }], links: [] })
  expect(await screen.findByText('This region has more than 800 network elements, so its sites are shown.')).toBeTruthy()

  await userEvent.click(screen.getByRole('button', { name: 'Show as table' }))
  expect((await screen.findByRole('row', { name: /^NR-S014/ })).textContent).toContain('5 network elements')
})
