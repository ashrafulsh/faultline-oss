import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import type { AccountingMinute, LossRecord } from '../../target/generated/intake'
import { App, routes } from '../App'
import { answer, MIRA, signedIn } from '../session/testing'
import { barsOf, BUCKETS, RANGES, spanOf } from './words'

const server = vi.fn<typeof fetch>()
const NOW = Date.now()

function before(seconds: number) {
  return new Date(NOW - seconds * 1000).toISOString()
}

const LOSS: LossRecord = { id: 'l1', sourceId: 's1', sourceName: 'nr-agg-03', reason: 'QUEUE_FULL', from: before(120), to: before(60), count: 1200 }
const MINUTE: AccountingMinute = { minute: before(300), received: 60_000, published: 50_000, folded: 8_000, spooled: 400, rejected: 0, dropped: 1_600, gap: false }

interface Content {
  losses?: LossRecord[]
  minutes?: AccountingMinute[]
  silent?: object[]
  unowned?: object
}

function intake({ losses = [], minutes = [], silent = [], unowned }: Content) {
  server.mockImplementation((url) => {
    const { pathname } = new URL(String(url), 'http://console')
    if (pathname.endsWith('/losses')) return answer(200, losses)
    if (pathname.endsWith('/accounting')) return answer(200, minutes)
    if (pathname.endsWith('/silent-sources')) return answer(200, silent)
    if (pathname.endsWith('/unowned-messages') && unowned) return answer(200, unowned)
    return answer(404, { detail: pathname })
  })
}

function open(path: string, permissions = MIRA.permissions) {
  const session = signedIn(server, { ...MIRA, permissions })
  vi.stubGlobal('fetch', (...asked: Parameters<typeof fetch>) => (asked[0] === '/api/session' ? session : server)(...asked))
  render(<App router={createMemoryRouter(routes, { initialEntries: [path] })} />)
}

function asked(name: string) {
  return server.mock.calls.map(([url]) => new URL(String(url), 'http://console')).filter(({ pathname }) => pathname.endsWith(name))
}

beforeEach(() => {
  server.mockReset()
})

afterEach(cleanup)

test('a calm hour says so in one sentence and shows no strip', async () => {
  intake({ minutes: [{ ...MINUTE, spooled: 0, dropped: 0 }] })
  open('/admin/intake')

  expect(await screen.findByText('Nothing was lost in the last hour.')).toBeTruthy()
  expect(await screen.findByText('Every expected source was heard')).toBeTruthy()
  expect(screen.queryByRole('link', { name: 'See details' })).toBeNull()
})

test('every page of somebody who reads alarms says what was lost in the last hour', async () => {
  intake({ losses: [LOSS, { ...LOSS, id: 'l2', sourceId: 's2', count: 4 }, { ...LOSS, id: 'l3', count: null, reason: 'RESTART_GAP' }] })
  open('/elsewhere')

  const strip = await screen.findByRole('link', { name: 'See details' })
  const said = strip.parentElement?.textContent ?? ''
  expect(said).toContain('1,204 events from 2 sources were lost between ')
  expect(said).toContain('may be missing. Number unknown.')
  expect(said).not.toContain('whose they were')
})

test('a loss that nobody can place is said without a number', async () => {
  intake({ losses: [{ ...LOSS, sourceId: null, sourceName: null, count: null, reason: 'SOCKET_DROP' }] })
  open('/admin/intake')

  expect(await screen.findByText(/Some events may have been lost before Faultline could tell whose they were/)).toBeTruthy()
  expect(await screen.findByText(/Events may be missing in the last hour. Nobody knows how many/)).toBeTruthy()
  expect(await screen.findByText('Any source')).toBeTruthy()
})

test('the counts stand beside the chart and in its table', async () => {
  intake({ minutes: [MINUTE], losses: [LOSS], silent: [{ sourceId: 's9', name: 'nr-edge-17', elementId: null, since: before(600), lastSeenAt: null }] })
  open('/admin/intake')
  const chart = within(await screen.findByRole('figure', { name: 'Messages by what became of them' }))

  expect(chart.getAllByRole('listitem').map(({ textContent }) => textContent)).toEqual(['Delivered 50,000', 'Counted as repeats 8,000', 'Waiting on the disk 400', 'Refused 0', 'Lost 1,600'])
  await userEvent.click(chart.getByRole('button', { name: 'Show as table' }))
  expect(within(chart.getByRole('table')).getByText('1,600')).toBeTruthy()
  expect(screen.getByText('nr-edge-17')).toBeTruthy()
  expect(screen.getByText('nr-agg-03')).toBeTruthy()
})

test('another time is read again and stays in the address', async () => {
  intake({})
  open('/admin/intake?time=day')

  expect(await screen.findByText('Nothing was lost in the last 24 hours.')).toBeTruthy()
  const [first] = asked('/accounting')
  expect(Date.parse(first?.searchParams.get('to') ?? '') - Date.parse(first?.searchParams.get('from') ?? '')).toBe(86_400_000)
})

test('the platform administrator sees what belongs to nobody and the disk, and no losses of an operator', async () => {
  intake({ unowned: { spool: { bytes: 268_435_456, mostBytes: 1_073_741_824, lanes: 1 }, minutes: [{ minute: before(120), unregistered: 40, damaged: 2, droppedByTheSystem: 7 }] } })
  open('/admin/intake', ['quarantine:manage'])

  expect((await screen.findByRole('meter', { name: 'Disk for waiting events' })).getAttribute('aria-valuetext')).toBe('256 MiB of 1,024 MiB used')
  expect(screen.getByText(/The system threw/).textContent).toContain('7 messages away in the last hour')
  expect(screen.getByText(/more than its share/).textContent).toContain('1 device sends')
  expect(asked('/losses')).toEqual([])
})

test('a time in which nobody listened is not called quiet', async () => {
  intake({ losses: [{ ...LOSS, sourceId: null, sourceName: null, count: null, reason: 'RESTART_GAP' }] })
  open('/admin/intake')
  const chart = within(await screen.findByRole('figure', { name: 'Messages by what became of them' }))

  await waitFor(() => {
    expect(chart.getByText('Events may be missing')).toBeTruthy()
  })
  expect(screen.queryByText('No device sent anything in this time')).toBeNull()
  await userEvent.click(chart.getByRole('button', { name: 'Show as table' }))
  expect(within(chart.getByRole('table')).getAllByText('Events may be missing').length).toBeGreaterThan(0)
})

test('a list of losses that was cut and several restarts are not told as exact', async () => {
  const many = Array.from({ length: 998 }, (_, place): LossRecord => ({ ...LOSS, id: `m${String(place)}`, count: 1 }))
  const gap: LossRecord = { ...LOSS, sourceId: null, sourceName: null, count: null, reason: 'RESTART_GAP' }
  intake({ losses: [...many, { ...gap, id: 'g1' }, { ...gap, id: 'g2', from: before(1200), to: before(1190) }] })
  open('/elsewhere')

  const said = (await screen.findByRole('link', { name: 'See details' })).parentElement?.textContent ?? ''
  expect(said).toContain('At least 998 events from at least 1 source were lost between ')
  expect(said).toContain('Faultline did not listen 2 times')
})

test('when the losses cannot be read the strip says so', async () => {
  server.mockImplementation(() => answer(422, { detail: 'Not now.' }))
  open('/elsewhere')

  expect(await screen.findByText('Faultline cannot say at the moment whether events were lost.')).toBeTruthy()
})

test('a failure is shown with a way to try again', async () => {
  server.mockImplementation(() => answer(422, { detail: 'Not now.' }))
  open('/admin/intake')

  await waitFor(() => {
    expect(screen.getByText('The counts cannot be loaded')).toBeTruthy()
  })
  expect(screen.queryByText(/Nothing was lost/)).toBeNull()
})

test('minutes are put together into bars and none falls off the edge', () => {
  const range = RANGES.shift
  if (!range) throw new Error('no such range')
  const span = spanOf(range, Date.parse('2027-01-01T10:02:30Z'))
  expect(span).toEqual({ from: '2027-01-01T04:05:00.000Z', to: '2027-01-01T10:05:00.000Z' })
  const line = (minute: string) => ({ ...MINUTE, minute, published: 1 })
  const bars = barsOf([line('2027-01-01T04:05:00Z'), line('2027-01-01T04:09:00Z'), line('2027-01-01T10:04:00Z'), line('2027-01-01T10:05:00Z')], BUCKETS, span, range.minutes)

  expect(bars).toHaveLength(72)
  expect([bars[0], bars.at(-1)].map((bar) => bar?.values.published)).toEqual([2, 1])
})
