import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { useAddress } from './address'
import { DataTable, type Column, type ListAnswer } from './DataTable'
import type { Filter } from './FilterBar'
import { UiContext } from './settings'
import { show } from './testing'

interface Alarm {
  id: string
  resource: string
  repeats: number
}

const COLUMNS: Column<Alarm>[] = [
  { name: 'resource', title: 'Resource', type: 'text', value: (alarm) => alarm.resource, sortable: true },
  { name: 'repeats', title: 'Repeats', type: 'amount', value: (alarm) => alarm.repeats },
  { name: 'number', title: 'Number', type: 'id', value: (alarm) => alarm.id, optional: true },
]

const ALARMS: Alarm[] = [
  { id: 'AL-1', resource: 'edge-kvl-01 uplink', repeats: 5258 },
  { id: 'AL-2', resource: 'x'.repeat(200), repeats: -1204.1 },
]

function table(answer: Partial<ListAnswer<Alarm>> = {}, more: Partial<Parameters<typeof DataTable<Alarm>>[0]> = {}) {
  return (
    <DataTable
      name="alarms"
      label="Alarms"
      answer={{ data: ALARMS, error: null, isPending: false, dataUpdatedAt: Date.UTC(2026, 11, 23, 8), refetch: vi.fn(), ...answer }}
      columns={COLUMNS}
      rowId={(alarm) => alarm.id}
      empty={{ title: 'No alarms yet' }}
      detail={{ title: (alarm) => alarm.id, body: (alarm) => <p>Alarm of {alarm.resource}</p> }}
      {...more}
    />
  )
}

function row(name: string) {
  return screen.getByText(name).closest('tr') as HTMLTableRowElement
}

beforeEach(() => {
  localStorage.clear()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

test('sorting is written into the address and read back from it', async () => {
  const { address } = show(table())
  await userEvent.click(screen.getByRole('columnheader', { name: 'Resource' }))
  expect(address()).toBe('?sort=resource')
  await userEvent.click(screen.getByRole('columnheader', { name: 'Resource' }))
  expect(address()).toBe('?sort=-resource')
  cleanup()

  show(table(), '/?sort=-resource')
  expect(screen.getByRole('columnheader', { name: 'Resource' }).getAttribute('aria-sort')).toBe('descending')
})

test('Enter opens the row, Escape closes it and the focus is back on the row', async () => {
  const { address } = show(table())
  row('edge-kvl-01 uplink').focus()
  await userEvent.keyboard('{Enter}')
  expect(await screen.findByText('Alarm of edge-kvl-01 uplink')).toBeTruthy()
  expect(address()).toBe('?open=AL-1')

  await userEvent.keyboard('{Escape}')
  expect(address()).toBe('')
  await vi.waitFor(() => {
    expect(document.activeElement).toBe(row('edge-kvl-01 uplink'))
  })
})

test('a link with an open row shows its drawer', async () => {
  show(table(), '/?open=AL-1')
  expect(await screen.findByText('Alarm of edge-kvl-01 uplink')).toBeTruthy()
})

test('a link to a row that is not on this page says so', async () => {
  show(table(), '/?open=AL-9')
  expect(await screen.findByText('This entry is not on this page')).toBeTruthy()
})

test('an open row stays open when a new answer no longer has it', async () => {
  function Page() {
    const [alarms, setAlarms] = useState(ALARMS)
    return (
      <>
        <button
          onClick={() => {
            setAlarms([])
          }}
        >
          New answer
        </button>
        {table({ data: alarms })}
      </>
    )
  }
  show(<Page />, '/?open=AL-1')
  await screen.findByText('Alarm of edge-kvl-01 uplink')
  await userEvent.click(screen.getByText('New answer'))
  expect(screen.getByText('No alarms yet')).toBeTruthy()
  expect(screen.getByText('Alarm of edge-kvl-01 uplink')).toBeTruthy()
})

test('a detail that throws leaves the table, and the next row opens', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  const detail = {
    title: (alarm: Alarm) => alarm.id,
    body: (alarm: Alarm) => {
      if (alarm.id === 'AL-1') throw new Error('bug')
      return <p>Alarm {alarm.id}</p>
    },
  }
  show(table({}, { detail }), '/?open=AL-1')
  expect(await screen.findByText('This part of the page stopped working')).toBeTruthy()
  row('edge-kvl-01 uplink').focus()
  await userEvent.keyboard('{Escape}')
  row('x'.repeat(200)).focus()
  await userEvent.keyboard('{Enter}')
  expect(await screen.findByText('Alarm AL-2')).toBeTruthy()
})

test('opening and closing rows adds nothing to walk back through', async () => {
  const { address, back } = show(table())
  await userEvent.click(screen.getByRole('columnheader', { name: 'Resource' }))
  row('edge-kvl-01 uplink').focus()
  await userEvent.keyboard('{Enter}')
  await screen.findByText('Alarm of edge-kvl-01 uplink')
  await userEvent.keyboard('{Escape}')
  expect(address()).toBe('?sort=resource')
  await act(back)
  expect(address()).toBe('')
})

test('marking a name to copy it does not open the row', async () => {
  const { address } = show(table())
  const name = screen.getByText('edge-kvl-01 uplink')
  await userEvent.pointer([{ target: name, offset: 0, keys: '[MouseLeft>]' }, { target: name, offset: 8 }, { keys: '[/MouseLeft]' }])
  expect(getSelection()?.toString()).toBe('edge-kvl')
  expect(address()).toBe('')
  await userEvent.click(name)
  expect(address()).toBe('?open=AL-1')
})

function Fetching() {
  const sort = useAddress().read('sort')
  const [answered, setAnswered] = useState<string | null>(null)
  const isPending = sort !== answered
  return (
    <>
      <button
        onClick={() => {
          setAnswered(sort)
        }}
      >
        Answer
      </button>
      {table({ data: isPending ? undefined : sort ? [...ALARMS].reverse() : ALARMS, isPending }, { next: isPending ? undefined : 'AL-2' })}
    </>
  )
}

test('while the next answer loads the old rows and the focus stay', async () => {
  show(<Fetching />)
  const head = screen.getByRole('columnheader', { name: 'Resource' })
  head.focus()
  fireEvent.keyDown(head, { key: 'Enter', keyCode: 13 })
  expect(screen.getByRole('status', { name: 'Loading alarms' })).toBeTruthy()
  expect(screen.getByRole('group', { name: 'Alarms' }).getAttribute('aria-busy')).toBe('true')
  expect(screen.getByText('edge-kvl-01 uplink')).toBeTruthy()
  expect(document.activeElement).toBe(head)
  await userEvent.click(screen.getByRole('button', { name: 'Answer' }))
  expect(screen.queryByRole('status', { name: 'Loading alarms' })).toBeNull()
  expect(screen.getByRole('group', { name: 'Alarms' }).getAttribute('aria-busy')).toBe('false')
  expect(screen.getByRole('columnheader', { name: 'Resource' })).toBe(head)
})

test('turning the page moves the focus to the start of the list', async () => {
  show(table({}, { next: 'AL-2' }))
  await userEvent.click(screen.getByRole('button', { name: 'Next page' }))
  expect(document.activeElement).toBe(screen.getByRole('group', { name: 'Alarms' }))
})

test('the rows of one table are never shown for another one', () => {
  const view = show(<Swap />)
  fireEvent.click(view.getByRole('button', { name: 'Other table' }))
  expect(screen.queryByText('edge-kvl-01 uplink')).toBeNull()
  expect(screen.getByRole('status', { name: 'Loading alarms' })).toBeTruthy()
})

function Swap() {
  const [other, setOther] = useState(false)
  return (
    <>
      <button
        onClick={() => {
          setOther(true)
        }}
      >
        Other table
      </button>
      {table({ data: other ? undefined : ALARMS, isPending: other }, { name: other ? 'changes' : 'alarms' })}
    </>
  )
}

test('two tables on one page keep their own places', async () => {
  const { address } = show(
    <>
      {table({}, { next: 'AL-2' })}
      {table({}, { next: 'D-2', name: 'changes', label: 'Changes', prefix: 'changes' })}
    </>,
  )
  const changes = within(screen.getByRole('group', { name: 'Changes' }))
  await userEvent.click(changes.getByRole('columnheader', { name: 'Resource' }))
  await userEvent.click(changes.getByRole('button', { name: 'Next page' }))
  expect(address()).toBe('?changes.sort=resource&changes.cursor=D-2')
  expect(within(screen.getByRole('group', { name: 'Alarms' })).getByRole('columnheader', { name: 'Resource' }).getAttribute('aria-sort')).toBeNull()
})

test('Back after closing a row does not open it again', async () => {
  const { address, back } = show(table(), '/?sort=resource')
  row('edge-kvl-01 uplink').focus()
  await userEvent.keyboard('{Enter}')
  await screen.findByText('Alarm of edge-kvl-01 uplink')
  await userEvent.keyboard('{Escape}')
  await act(back)
  expect(address()).toBe('?sort=resource')
})

const FILTERS: Filter[] = [{ type: 'search', name: 'q', label: 'Resource name' }]

test('filters without a match do not alarm that there is no data', () => {
  show(table({ data: [] }, { filters: FILTERS }), '/?q=zzz')
  expect(screen.getByText('Nothing matches these filters')).toBeTruthy()
  expect(screen.queryByText('No alarms yet')).toBeNull()
})

test('a parameter that is no filter of this table does not hide that there is no data', () => {
  show(table({ data: [] }, { filters: FILTERS }), '/?tab=map')
  expect(screen.getByText('No alarms yet')).toBeTruthy()
})

test('the filters stay in view while the rows load', () => {
  show(table({ data: undefined, isPending: true }, { filters: FILTERS }))
  expect(screen.getByLabelText('Resource name')).toBeTruthy()
  expect(screen.getByRole('status', { name: 'Loading alarms' })).toBeTruthy()
})

test('a number shows its unit, and a missing one is not a zero', () => {
  const columns: Column<Alarm>[] = [{ name: 'tries', title: 'Tries', type: 'amount', unit: 'ms', value: (alarm) => (alarm.repeats > 0 ? 0 : null) }]
  show(table({}, { columns }))
  expect(screen.getAllByRole('cell').map(({ textContent }) => textContent)).toEqual(['0 ms', '–'])
  expect(screen.getByText('0 ms').closest('td')?.style.textAlign).toBe('right')
})

test('a table without optional columns has no empty bar above it', () => {
  const { container } = show(table({}, { columns: COLUMNS.slice(0, 2) }))
  expect(container.querySelector('.fl-table-tools')).toBeNull()
})

test.each([2, 201])('head and %i rows are one table for a screen reader', (count) => {
  const many = Array.from({ length: count }, (_, number) => ({ id: `AL-${String(number)}`, resource: `Resource ${String(number)}`, repeats: 100 }))
  show(table({ data: many }))
  const whole = screen.getByRole('table', { name: 'Alarms' })
  expect(whole.getAttribute('aria-rowcount')).toBe(String(count + 1))
  expect(within(whole).getAllByRole('columnheader')).toHaveLength(3)
  const first = within(whole).getByText('Resource 0').closest('[role=row]') as HTMLElement
  expect(first.getAttribute('aria-rowindex')).toBe('2')
  expect(within(first).getAllByRole('cell')).toHaveLength(3)
  expect(screen.getAllByRole('table')).toHaveLength(1)
})

test('copying a number does not open the row', async () => {
  const { address } = show(table())
  await userEvent.click(screen.getByRole('button', { name: 'Copy AL-1' }))
  await userEvent.keyboard('{Enter}')
  expect(address()).toBe('')
})

test('a very long name stays on one line and is whole in the title', () => {
  show(table())
  const name = screen.getByText('x'.repeat(200))
  expect(name.className).toBe('fl-one-line')
  expect(name.title).toBe('x'.repeat(200))
})

test('amounts are right aligned and exact', () => {
  show(table())
  const cell = screen.getByText((text) => text.replace(/\s/g, ' ') === '-1,204.1').closest('td')
  expect(cell?.style.textAlign).toBe('right')
})

test('paging keeps the sort order, and a new sort order starts at the first page', async () => {
  const { address } = show(table({}, { next: 'AL-2' }), '/?sort=resource')
  await userEvent.click(screen.getByRole('button', { name: 'Next page' }))
  expect(address()).toBe('?sort=resource&cursor=AL-2')
  await userEvent.click(screen.getByRole('columnheader', { name: 'Resource' }))
  expect(address()).toBe('?sort=-resource')
})

test('an empty later page leads back to the first one', async () => {
  const { address } = show(table({ data: [] }), '/?cursor=AL-9')
  expect(screen.getByText('There is nothing on this page any more')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'First page' }))
  expect(address()).toBe('')
  expect(screen.getByText('No alarms yet')).toBeTruthy()
})

test('an empty first page with more behind it still leads on', async () => {
  const { address } = show(table({ data: [] }, { next: 'AL-2' }))
  expect(screen.queryByText('No alarms yet')).toBeNull()
  await userEvent.click(screen.getByRole('button', { name: 'Next page' }))
  expect(address()).toBe('?cursor=AL-2')
})

test('hidden columns are remembered for the user and the table', async () => {
  show(table())
  await userEvent.click(screen.getByRole('button', { name: 'Columns' }))
  await userEvent.click(await screen.findByRole('checkbox', { name: 'Number' }))
  expect(screen.queryByRole('columnheader', { name: 'Number' })).toBeNull()
  expect(localStorage.getItem('fl.hidden.ingrid.alarms')).toBe('["number"]')
  cleanup()

  show(table())
  expect(screen.queryByRole('columnheader', { name: 'Number' })).toBeNull()
})

test('another user of the same browser has their own columns', () => {
  localStorage.setItem('fl.hidden.ingrid.alarms', '["number"]')
  const page = (user: string) => (
    <UiContext value={{ locale: 'en-US', zone: 'America/Chicago', user }}>
      <MemoryRouter>{table()}</MemoryRouter>
    </UiContext>
  )
  const view = render(page('ingrid'))
  expect(screen.queryByRole('columnheader', { name: 'Number' })).toBeNull()
  view.rerender(page('tarek'))
  expect(screen.getByRole('columnheader', { name: 'Number' })).toBeTruthy()
})

test.each(['not json', '{"number":true}', '[1]'])('a broken memory of columns is ignored: %s', (kept) => {
  localStorage.setItem('fl.hidden.ingrid.alarms', kept)
  show(table())
  expect(screen.getByRole('columnheader', { name: 'Number' })).toBeTruthy()
})

test('a browser that keeps nothing still hides the column', async () => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('full', 'QuotaExceededError')
  })
  show(table())
  await userEvent.click(screen.getByRole('button', { name: 'Columns' }))
  await userEvent.click(await screen.findByRole('checkbox', { name: 'Number' }))
  expect(screen.queryByRole('columnheader', { name: 'Number' })).toBeNull()
})

test('old rows stay in view with their time when the server fails', async () => {
  const refetch = vi.fn()
  show(table({ error: new Error('The server cannot be reached.'), refetch }))
  const notice = screen.getByRole('alert')
  expect(notice.textContent).toContain('Shown as of 2026-12-23 02:00:00 CST')
  expect(screen.getByText('edge-kvl-01 uplink')).toBeTruthy()
  await userEvent.click(within(notice).getByRole('button', { name: 'Retry' }))
  expect(refetch).toHaveBeenCalledOnce()
})

test('a list of 201 rows draws only the rows in view', () => {
  const many = Array.from({ length: 201 }, (_, number) => ({ id: `AL-${String(number)}`, resource: `Resource ${String(number)}`, repeats: 100 }))
  show(table({ data: many }))
  expect(screen.getByText('Resource 0')).toBeTruthy()
  expect(screen.queryByText('Resource 200')).toBeNull()
})

test('a part that throws leaves the rest of the page alone', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  const broken: Column<Alarm>[] = [{ name: 'x', title: 'X', type: 'text', value: () => { throw new Error('bug') } }]
  show(
    <>
      <p>Rest of the page</p>
      <DataTable
        name="broken"
        label="Alarms"
        answer={{ data: ALARMS, error: null, isPending: false, dataUpdatedAt: 0, refetch: vi.fn() }}
        columns={broken}
        rowId={(alarm) => alarm.id}
        empty={{ title: 'No alarms yet' }}
      />
    </>,
  )
  await act(() => Promise.resolve())
  expect(screen.getByText('This part of the page stopped working')).toBeTruthy()
  expect(screen.getByText('Rest of the page')).toBeTruthy()
})

test('there is no choice of columns while there are no rows', () => {
  show(table({ data: [] }))
  expect(screen.queryByRole('button', { name: 'Columns' })).toBeNull()
})

test('a failure stays in view while the server is asked again', () => {
  function Asking() {
    const [asking, setAsking] = useState(false)
    return (
      <>
        <button
          onClick={() => {
            setAsking(true)
          }}
        >
          Ask
        </button>
        {table({ data: undefined, error: asking ? null : new Error('The server cannot be reached.'), isPending: asking })}
      </>
    )
  }
  show(<Asking />)
  fireEvent.click(screen.getByRole('button', { name: 'Ask' }))
  expect(screen.getByText('The server cannot be reached.')).toBeTruthy()
  expect(screen.queryByRole('status', { name: 'Loading alarms' })).toBeNull()
})

test('a table without anything to press can still be scrolled with the keyboard', () => {
  const { container } = show(table({}, { detail: undefined, columns: COLUMNS.slice(0, 2) }))
  const rows = container.querySelector('.ant-table-body')
  expect([rows?.getAttribute('tabindex'), rows?.getAttribute('role')]).toEqual(['0', 'rowgroup'])
  cleanup()

  expect(show(table()).container.querySelector('.ant-table-body')?.hasAttribute('tabindex')).toBe(false)
})

function Steps({ steps, more }: { steps: Partial<ListAnswer<Alarm>>[]; more?: Parameters<typeof table>[1] }) {
  const [step, setStep] = useState(0)
  return (
    <>
      <button
        onClick={() => {
          setStep(step + 1)
        }}
      >
        Step
      </button>
      {table(steps[step], more)}
    </>
  )
}

function step() {
  fireEvent.click(screen.getByRole('button', { name: 'Step' }))
}

test('after an empty answer the next one is awaited, not called empty', () => {
  show(<Steps steps={[{ data: [] }, { data: undefined, isPending: true }]} />)
  expect(screen.getByText('No alarms yet')).toBeTruthy()
  step()
  expect(screen.queryByText('No alarms yet')).toBeNull()
  expect(screen.getAllByRole('status', { name: 'Loading alarms' })).toHaveLength(1)
})

test('a failure after rows were shown stays while the server is asked again', () => {
  const failed = { data: undefined, error: new Error('The server cannot be reached.') }
  show(<Steps steps={[{}, { data: undefined, isPending: true }, failed, { data: undefined, isPending: true }]} />)
  step()
  expect(screen.getByText('edge-kvl-01 uplink')).toBeTruthy()
  step()
  expect(screen.getByText('The server cannot be reached.')).toBeTruthy()
  step()
  expect(screen.getByText('The server cannot be reached.')).toBeTruthy()
  expect(screen.queryByText('edge-kvl-01 uplink')).toBeNull()
})

test('the bar above the table stays while the next page loads', () => {
  show(<Steps steps={[{ data: undefined, isPending: true }, {}, { data: undefined, isPending: true }, { data: [] }]} />)
  expect(screen.getByRole('button', { name: 'Columns' })).toBeTruthy()
  step()
  expect(screen.getByRole('button', { name: 'Columns' })).toBeTruthy()
  step()
  expect(screen.getByRole('button', { name: 'Columns' })).toBeTruthy()
  step()
  expect(screen.queryByRole('button', { name: 'Columns' })).toBeNull()
})

test('what was typed for one row is not shown for another one', async () => {
  function Note({ about }: { about: string }) {
    const { change } = useAddress()
    return (
      <>
        <input aria-label={`Note for ${about}`} />
        <button
          onClick={() => {
            change({ open: 'AL-2' })
          }}
        >
          Next alarm
        </button>
      </>
    )
  }
  show(table({}, { detail: { title: (alarm) => alarm.id, body: (alarm) => <Note about={alarm.id} /> } }), '/?open=AL-1')
  await userEvent.type(await screen.findByLabelText('Note for AL-1'), 'mine')
  await userEvent.click(screen.getByRole('button', { name: 'Next alarm' }))
  expect((await screen.findByLabelText<HTMLInputElement>('Note for AL-2')).value).toBe('')
})

test('a long list without anything to press is scrolled with the keys', () => {
  const many = Array.from({ length: 201 }, (_, index) => ({ id: `AL-${String(index)}`, resource: `port ${String(index)}`, repeats: index }))
  const { container } = show(table({ data: many }, { detail: undefined, columns: COLUMNS.slice(0, 2) }))
  const rows = container.querySelector('.ant-table-tbody-virtual-holder') as HTMLElement
  expect([rows.getAttribute('tabindex'), rows.getAttribute('role')]).toEqual(['0', 'rowgroup'])
  Object.defineProperty(rows, 'scrollHeight', { value: 7000 })
  const places = ['ArrowDown', 'PageDown', 'ArrowUp', 'End', 'Home'].map((key) => {
    fireEvent.keyDown(rows, { key })
    return rows.scrollTop
  })
  expect(places).toEqual([35, 600, 565, 7000, 0])
})
