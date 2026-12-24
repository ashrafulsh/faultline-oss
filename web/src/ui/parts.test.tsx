import { act, cleanup, fireEvent, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { theme } from 'antd'
import type { ReactNode } from 'react'
import { afterEach, expect, test, vi } from 'vitest'
import { Amount, AppFrame, ConfirmAction, IdText, PageHeader, StateView, StatusTag, When, type Area } from './index'
import { show } from './testing'
import { color } from './theme'

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

function textOf(part: ReactNode) {
  return show(part).container.textContent.replace(/\s/g, ' ')
}

const LONG_ID = '019430c2-7a00-7000-8000-00000000beef'

test.each<[string, ReactNode, string[]]>([
  ['empty', <StateView kind="empty" title="No alarms yet"><p>Add a device first.</p></StateView>, ['No alarms yet', 'Add a device first.']],
  ['error', <StateView kind="error" title="Not loaded" failure={{ message: 'The database is away.', traceId: LONG_ID }} onRetry={vi.fn()} />, ['Not loaded', 'The database is away.', 'Retry', `Trace id: ${LONG_ID}`]],
  ['forbidden', <StateView kind="forbidden" permission="alarm.read" />, ['You may not open this page', 'alarm.read']],
  ['old', <StateView kind="old" since="2026-12-23T08:00:00Z" failure={{ message: 'The server is away.' }} onRetry={vi.fn()} />, ['Shown as of 2026-12-23 02:00:00 CST', 'The server is away.']],
])('the state "%s" says its words', (_name, part, words) => {
  const text = textOf(part)
  for (const word of words) expect(text).toContain(word)
})

test('the state "loading" has a name for screen readers', () => {
  show(<StateView kind="loading" label="Loading alarms" shape="rows" />)
  expect(screen.getByRole('status', { name: 'Loading alarms' })).toBeTruthy()
})

test.each([
  [1204, undefined, '1,204'],
  [-27.35, 'dBm', '-27.35 dBm'],
  [-0, undefined, '0'],
  [-0.001, '%', '0 %'],
  [Number.NaN, undefined, 'NaN'],
  [99_999_999_999_999, undefined, '99,999,999,999,999'],
])('%d with the unit %s is shown as %s', (value, unit, shown) => {
  expect(textOf(<Amount value={value} unit={unit} />)).toBe(shown)
})

test('a time is shown in the zone of the viewer and exactly on focus', async () => {
  show(<When at="2027-03-01T05:30:07.250Z" />)
  fireEvent.focus(screen.getByText('2027-02-28 23:30:07 CST'))
  expect((await screen.findByRole('tooltip')).textContent).toBe('Sunday 2027-02-28 23:30:07.250 GMT-06:00, America/Chicago')
})

test('a time in a table is exact in its title', () => {
  show(<When at="2027-03-01T05:30:00Z" plain />)
  expect(screen.getByTitle('Sunday 2027-02-28 23:30:00.000 GMT-06:00, America/Chicago')).toBeTruthy()
})

test('animations stop as soon as the system asks for it', () => {
  let reduced = false
  let tell: () => void = () => undefined
  const asks = vi.spyOn(globalThis, 'matchMedia').mockImplementation(
    (media) =>
      ({
        media,
        get matches() {
          return reduced
        },
        addEventListener: (_type: string, listener: () => void) => (tell = listener),
        removeEventListener: () => undefined,
      }) as unknown as MediaQueryList,
  )
  function Motion() {
    return <output>{String(theme.useToken().token.motion)}</output>
  }
  show(<Motion />)
  expect(screen.getByRole('status').textContent).toBe('true')
  reduced = true
  act(() => {
    tell()
  })
  expect(screen.getByRole('status').textContent).toBe('false')
  expect(asks).toHaveBeenCalledWith('(prefers-reduced-motion: reduce)')
})

test('a day stays the same day in every zone', () => {
  expect(textOf(<When at="2026-11-30" />)).toBe('2026-11-30')
})

test('a time that cannot be read is shown as it came', () => {
  expect(textOf(<When at="yesterday" />)).toBe('yesterday')
})

test.each([
  ['2027-11-07T05:00:00Z', '2027-11-07 00:00:00 CDT'],
  ['2027-11-07T06:30:00Z', '2027-11-07 01:30:00 CDT'],
  ['2027-11-07T07:30:00Z', '2027-11-07 01:30:00 CST'],
])('the day of 25 hours in Chicago: %s is %s', (at, shown) => {
  expect(textOf(<When at={at} />)).toBe(shown)
})

test('an id is short on the page and whole in the copy', async () => {
  const user = userEvent.setup()
  show(<IdText id={LONG_ID} />)
  expect(screen.getByTitle(LONG_ID).textContent).toBe(LONG_ID)
  expect(screen.getByText('019430c2').className).toBe('fl-id-head')
  await user.click(screen.getByRole('button', { name: `Copy ${LONG_ID}` }))
  expect(await navigator.clipboard.readText()).toBe(LONG_ID)
  expect(await screen.findByText('Copied')).toBeTruthy()
})

test('a number that people read stays whole', () => {
  expect(textOf(<IdText id="AL-2026-004112" />)).toContain('AL-2026-004112')
})

test('without the right to copy the whole id is shown', async () => {
  const user = userEvent.setup()
  vi.spyOn(navigator.clipboard, 'writeText').mockRejectedValue(new DOMException('no', 'NotAllowedError'))
  show(<IdText id={LONG_ID} />)
  await user.click(screen.getByRole('button', { name: `Copy ${LONG_ID}` }))
  expect(await screen.findByText(LONG_ID)).toBeTruthy()
  await act(() => new Promise((done) => setTimeout(done, 2100)))
  expect(screen.getByText(LONG_ID)).toBeTruthy()
})

test('a state that the map does not know is shown as text', () => {
  expect(textOf(<StatusTag state="FROZEN" states={{}} />)).toBe('FROZEN')
})

test('Escape in a confirmation changes nothing', async () => {
  vi.spyOn(globalThis, 'matchMedia').mockReturnValue({ matches: true, addEventListener: vi.fn(), removeEventListener: vi.fn() } as unknown as MediaQueryList)
  const run = vi.fn(() => Promise.resolve())
  show(<ConfirmAction action="Terminate alarm" object="AL-1" effect="This cannot be undone." onConfirm={run} />)
  await userEvent.click(screen.getByRole('button', { name: 'Terminate alarm' }))
  expect(await screen.findByText('Terminate alarm: AL-1')).toBeTruthy()
  await userEvent.keyboard('{Escape}')
  await vi.waitFor(() => {
    expect(screen.queryByRole('dialog')).toBeNull()
  })
  expect(run).not.toHaveBeenCalled()
})

test('a confirmation asks for the reason, shows a refusal and runs once per click', async () => {
  const run = vi.fn<(reason: string) => Promise<void>>().mockRejectedValueOnce(Object.assign(new Error('The alarm is cleared.'), { traceId: '4bf92f35' })).mockResolvedValue()
  show(<ConfirmAction action="Terminate alarm" object="AL-1" effect="This cannot be undone." askReason onConfirm={run} />)
  await userEvent.click(screen.getByRole('button', { name: 'Terminate alarm' }))
  const confirm = () => screen.getAllByRole<HTMLButtonElement>('button', { name: /Terminate alarm$/ }).at(-1) as HTMLButtonElement
  expect(confirm().disabled).toBe(true)
  await userEvent.type(screen.getByLabelText('Reason, kept with the change'), ' device removed ')
  await userEvent.click(confirm())
  expect((await screen.findByRole('alert')).textContent).toBe('The alarm is cleared.Trace id: 4bf92f35')
  await userEvent.click(confirm())
  expect(run.mock.calls).toEqual([['device removed'], ['device removed']])
})

const AREAS: Area[] = [
  { label: 'Watch', pages: [{ to: '/alarms', label: 'Alarms' }, { to: '/incidents', label: 'Incidents' }] },
  { label: 'Network', pages: [{ to: '/resources', label: 'Resources' }] },
]

test('the menu lists every page and marks the open one', () => {
  show(<AppFrame areas={AREAS} account="Ingrid Solbakken">Text</AppFrame>, '/incidents/IN-1')
  const menu = within(screen.getByRole('navigation', { name: 'Main' }))
  expect(menu.getAllByRole('link').map(({ textContent }) => textContent)).toEqual(['Alarms', 'Incidents', 'Resources'])
  expect(menu.getAllByRole('link').map((link) => link.getAttribute('aria-current'))).toEqual([null, 'page', null])
  expect(within(menu.getByRole('list', { name: 'Network' })).getByRole('link', { name: 'Resources' })).toBeTruthy()
  expect(screen.getByText('Ingrid Solbakken')).toBeTruthy()
})

test('an address outside the menu marks no page', () => {
  show(<AppFrame areas={AREAS}>Text</AppFrame>, '/nowhere')
  expect(screen.getAllByRole('link').filter((link) => link.hasAttribute('aria-current'))).toEqual([])
})

test('the menu of a narrow page closes after a choice', async () => {
  show(<AppFrame areas={AREAS}>Text</AppFrame>, '/alarms')
  await userEvent.click(screen.getByRole('button', { name: 'Open the menu' }))
  const menu = within(await screen.findByRole('dialog'))
  await userEvent.click(menu.getByRole('link', { name: 'Resources' }))
  await vi.waitFor(() => {
    expect(screen.queryByRole('dialog')).toBeNull()
  })
})

const ground = () => getComputedStyle(document.documentElement).getPropertyValue('--fl-canvas')

test('the console opens dark, and the light colours stay after a reload', async () => {
  localStorage.clear()
  show(<AppFrame areas={AREAS}>Text</AppFrame>)
  expect(ground()).toBe(color.dark.canvas)
  await userEvent.click(screen.getByRole('button', { name: 'Light colours' }))
  expect(ground()).toBe(color.light.canvas)
  cleanup()

  show(<AppFrame areas={AREAS}>Text</AppFrame>)
  expect(ground()).toBe(color.light.canvas)
  await userEvent.click(screen.getByRole('button', { name: 'Dark colours' }))
  expect(ground()).toBe(color.dark.canvas)
})

test.each(['not json', '"sepia"', '{}'])('a broken memory of the colours opens the dark ones: %s', (kept) => {
  localStorage.setItem('fl.look', kept)
  show(<p>Text</p>)
  expect(ground()).toBe(color.dark.canvas)
})

test('the tab names the page', () => {
  show(<PageHeader title="Received events" />)
  expect(document.title).toBe('Received events - Faultline')
})
