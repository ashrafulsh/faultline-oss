import { TableOutlined } from '@ant-design/icons'
import { Button, Checkbox, Drawer, Popover, Table, type TableColumnType } from 'antd'
import { useRef, useState, type ComponentProps, type Key, type KeyboardEvent, type MouseEvent, type ReactNode } from 'react'
import { useLocation } from 'react-router'
import { PLACE, useAddress } from './address'
import { Amount, showAmount } from './Amount'
import { useHiddenColumns } from './columnChoice'
import { asFailure, type Failure } from './failure'
import { FilterBar, narrows, type Filter } from './FilterBar'
import { IdText } from './IdText'
import { PartBoundary } from './PartBoundary'
import { useSettings } from './settings'
import { StateView } from './StateView'
import { StatusTag, type StateMap } from './StatusTag'
import { When } from './When'

interface ColumnBase {
  name: string
  title: string
  width?: number
  sortable?: boolean
  optional?: boolean
}

export type Column<Row> = ColumnBase &
  (
    | { type: 'text' | 'time' | 'id'; value: (row: Row) => string | null | undefined }
    | { type: 'amount'; unit?: string; value: (row: Row) => number | null | undefined }
    | { type: 'state'; value: (row: Row) => string | null | undefined; states: StateMap }
  )

export interface ListAnswer<Row> {
  data: readonly Row[] | undefined
  error: Error | null
  isPending: boolean
  dataUpdatedAt: number
  refetch: () => unknown
}

interface RowDetail<Row> {
  title: (row: Row) => string
  body: (row: Row) => ReactNode
  apart?: Pick<ListAnswer<Row>, 'error' | 'isPending'> & { row: Row | undefined }
}

interface DataTableProps<Row> {
  name: string
  prefix?: string
  label: string
  answer: ListAnswer<Row>
  columns: Column<Row>[]
  rowId: (row: Row) => string
  next?: string | undefined
  filters?: Filter[]
  empty: { title: string; next?: ReactNode }
  detail?: RowDetail<Row>
}

const WIDTH: Record<Column<unknown>['type'], number> = { text: 200, amount: 110, time: 180, state: 140, id: 170 }
const CELL_PADDING = 24
const DIGIT_WIDTH = 8
const VIRTUAL_ABOVE = 200
const VIRTUAL_HEIGHT = 600
const ROW_HEIGHT = 35
const STEPS: Record<string, number> = { ArrowDown: ROW_HEIGHT, ArrowUp: -ROW_HEIGHT, PageDown: VIRTUAL_HEIGHT - ROW_HEIGHT, PageUp: ROW_HEIGHT - VIRTUAL_HEIGHT }
const DRAWN_ROWS = '.ant-table-tbody-virtual-holder'
const NOTHING = '–'
const QUIET = { spinning: false, 'aria-live': undefined, 'aria-busy': undefined }
const HALVES = { table: Half, header: { table: Half } }

function Half(props: ComponentProps<'table'>) {
  return <table {...props} role="presentation" />
}

function reachByKeyboard(table: HTMLDivElement | null) {
  const rows = table?.querySelector(`.ant-table-body, ${DRAWN_ROWS}`)
  rows?.setAttribute('role', 'rowgroup')
  rows?.setAttribute('tabindex', '0')
}

function scrollWithKeys(event: KeyboardEvent) {
  const rows = event.currentTarget.querySelector(DRAWN_ROWS)
  const places: Record<string, number> = { Home: 0, End: rows?.scrollHeight ?? 0 }
  const place = places[event.key] ?? (rows?.scrollTop ?? 0) + (STEPS[event.key] ?? 0)
  if (!rows || !(event.key in places || event.key in STEPS)) return
  event.preventDefault()
  rows.scrollTop = place
}

function isControl(target: EventTarget) {
  return target instanceof Element && target.closest('button, a, input') !== null
}

function isMarkingText() {
  return getSelection()?.isCollapsed === false
}

function cell<Row>(column: Column<Row>, row: Row): ReactNode {
  if (column.type === 'amount') {
    const amount = column.value(row)
    return typeof amount === 'number' ? <Amount value={amount} unit={column.unit} /> : NOTHING
  }
  const value = column.value(row)
  if (value === null || value === undefined || value === '') return NOTHING
  switch (column.type) {
    case 'time':
      return <When at={value} plain />
    case 'id':
      return <IdText id={value} />
    case 'state':
      return <StatusTag state={value} states={column.states} />
    case 'text':
      return (
        <span className="fl-one-line" title={value} dir="auto">
          {value}
        </span>
      )
  }
}

function widthOf<Row>(column: Column<Row>, rows: readonly Row[], locale: string) {
  if (column.width !== undefined) return column.width
  if (column.type !== 'amount') return WIDTH[column.type]
  const largest = rows.reduce((most, row) => Math.max(most, Math.abs(column.value(row) ?? 0)), 0)
  return Math.max(WIDTH.amount, CELL_PADDING + showAmount(-largest, locale, column.unit).length * DIGIT_WIDTH)
}

function ColumnChoice<Row>({ columns, hidden, onChange }: { columns: Column<Row>[]; hidden: string[]; onChange: (hidden: string[]) => void }) {
  const optional = columns.filter((column) => column.optional)
  const boxes = (
    <Checkbox.Group
      className="fl-column-choice"
      options={optional.map(({ name, title }) => ({ value: name, label: title }))}
      value={optional.map(({ name }) => name).filter((name) => !hidden.includes(name))}
      onChange={(shown) => {
        onChange(optional.map(({ name }) => name).filter((name) => !shown.includes(name)))
      }}
    />
  )
  return (
    <Popover content={boxes} trigger="click" placement="bottomRight">
      <Button type="text" icon={<TableOutlined aria-hidden />}>
        Columns
      </Button>
    </Popover>
  )
}

function Pages({ next, prefix, onTurn }: { next: string | undefined; prefix: string | undefined; onTurn: () => void }) {
  const { read, change } = useAddress(prefix)
  const later = read(PLACE) !== null
  if (!later && !next) return null
  return (
    <nav aria-label="Pages" className="fl-pages">
      <Button
        disabled={!later}
        onClick={() => {
          change({})
          onTurn()
        }}
      >
        First page
      </Button>
      <Button
        disabled={!next}
        onClick={() => {
          change({ [PLACE]: next })
          onTurn()
        }}
      >
        Next page
      </Button>
    </nav>
  )
}

function Rows<Row extends object>(props: DataTableProps<Row> & { rows: readonly Row[]; hidden: string[]; onTurn: () => void }) {
  const { label, columns, rows, rowId, next, filters = [], empty, detail, hidden, prefix, onTurn } = props
  const { read, change } = useAddress(prefix)
  const { locale } = useSettings()
  const sort = read('sort') ?? ''
  const pages = <Pages next={next} prefix={prefix} onTurn={onTurn} />

  if (rows.length === 0 && (next || read(PLACE))) {
    return (
      <>
        <StateView kind="empty" title="There is nothing on this page any more" />
        {pages}
      </>
    )
  }
  if (rows.length === 0 && filters.some((filter) => narrows(filter) && read(filter.name))) {
    return (
      <StateView kind="empty" title="Nothing matches these filters">
        <p>Change or clear a filter to see more.</p>
      </StateView>
    )
  }
  if (rows.length === 0) {
    return (
      <StateView kind="empty" title={empty.title}>
        {empty.next}
      </StateView>
    )
  }

  const shown = columns.filter((column) => !(column.optional && hidden.includes(column.name)))
  const flexible = shown.find((column) => column.type === 'text' && column.width === undefined)
  const width = shown.reduce((total, column) => total + widthOf(column, rows, locale), 0)
  const virtual = rows.length > VIRTUAL_ABOVE
  const tableColumns = shown.map((column): TableColumnType<Row> => {
    const direction = sort === column.name ? 'ascend' : sort === `-${column.name}` ? 'descend' : null
    return {
      key: column.name,
      title: column.title,
      onHeaderCell: () => ({ role: 'columnheader' }),
      onCell: () => ({ role: 'cell' }),
      align: column.type === 'amount' ? 'right' : 'left',
      ...(column === flexible && !virtual ? {} : { width: widthOf(column, rows, locale) }),
      ...(column.sortable ? { sorter: true, sortOrder: direction } : {}),
      render: (_value: unknown, row: Row) => cell(column, row),
    }
  })

  const open = (row: Row) => {
    change({ open: rowId(row) }, { keepPlace: true, replace: true })
  }

  return (
    <>
      <div ref={detail ? undefined : reachByKeyboard} onKeyDown={virtual ? scrollWithKeys : undefined} role="table" aria-label={label} aria-rowcount={rows.length + 1}>
        <Table<Row>
          components={HALVES}
          loading={QUIET}
          onHeaderRow={() => ({ role: 'row', 'aria-rowindex': 1 })}
          className="fl-table"
          size="small"
          tableLayout="fixed"
          rowKey={(row): Key => rowId(row)}
          pagination={false}
          showSorterTooltip={false}
          dataSource={rows}
          columns={tableColumns}
          virtual={virtual}
          scroll={virtual ? { x: width, y: VIRTUAL_HEIGHT } : { x: width }}
          {...(virtual ? {} : { sticky: true })}
          rowClassName={(row) => (rowId(row) === read('open') ? 'ant-table-row-selected' : '')}
          onChange={(_pages, _filters, sorter) => {
            const { columnKey, order } = Array.isArray(sorter) ? { columnKey: undefined, order: undefined } : sorter
            change({ sort: order ? `${order === 'descend' ? '-' : ''}${String(columnKey)}` : undefined })
          }}
          onRow={(row, index = 0) => ({
            role: 'row',
            'aria-rowindex': index + 2,
            ...(detail
              ? {
                  tabIndex: 0,
                  className: 'fl-opens',
                  onClick: (event: MouseEvent) => {
                    if (!isControl(event.target) && !isMarkingText()) open(row)
                  },
                  onKeyDown: (event: KeyboardEvent) => {
                    if (event.key === 'Enter' && !isControl(event.target)) open(row)
                  },
                }
              : {}),
          })}
        />
      </div>
      {pages}
    </>
  )
}

function Body<Row>({ detail, row }: { detail: RowDetail<Row>; row: Row }) {
  return detail.body(row)
}

function Detail<Row>({ detail, rows, rowId, prefix }: { detail: RowDetail<Row>; rows: readonly Row[]; rowId: (row: Row) => string; prefix: string | undefined }) {
  const { read, change } = useAddress(prefix)
  const [seen, setSeen] = useState<Row>()
  const wanted = read('open')
  const apart = detail.apart?.row
  const found = [...rows, ...(apart ? [apart] : [])].find((row) => rowId(row) === wanted)
  if (found && found !== seen) setSeen(found)
  const shown = seen && (wanted === null || rowId(seen) === wanted) ? seen : undefined
  return (
    <Drawer
      title={<span className="fl-long-text">{shown ? detail.title(shown) : ''}</span>}
      size={480}
      destroyOnHidden
      open={wanted !== null}
      onClose={() => {
        change({ open: undefined }, { keepPlace: true, replace: true })
      }}
    >
      {shown ? (
        <PartBoundary key={rowId(shown)}>
          <Body detail={detail} row={shown} />
        </PartBoundary>
      ) : detail.apart?.isPending ? (
        <StateView kind="loading" label="Loading the entry" />
      ) : (
        <StateView kind="empty" title="This entry is not on this page">
          <p>Close this and search for it in the list.</p>
        </StateView>
      )}
    </Drawer>
  )
}

function Answer<Row extends object>(props: DataTableProps<Row> & { hidden: string[] }) {
  const { answer, label, next } = props
  const { data, error, isPending, dataUpdatedAt, refetch } = answer
  const whole = useRef<HTMLDivElement>(null)
  const [last, setLast] = useState({ data, next })
  const [lastError, setLastError] = useState(error)
  if (data && (last.data !== data || last.next !== next)) setLast({ data, next })
  if ((error ?? data) && lastError !== error) setLastError(error)
  const loading = `Loading ${label.toLowerCase()}`
  const failure: Failure | null = error ?? (isPending ? lastError : null)
  const waiting = isPending && !failure
  const shown = waiting ? last : { data, next }
  const bones = waiting && !last.data?.length
  if (!shown.data && !bones) {
    return <StateView kind="error" title={`${label} cannot be loaded`} failure={asFailure(failure)} onRetry={refetch} />
  }
  return (
    <PartBoundary>
      {error ? <StateView kind="old" since={new Date(dataUpdatedAt).toISOString()} failure={asFailure(error)} onRetry={refetch} /> : null}
      <div ref={whole} role="group" aria-label={label} aria-busy={isPending} tabIndex={-1} className="fl-list">
        {bones ? (
          <StateView kind="loading" shape="rows" label={loading} />
        ) : (
          <>
            {isPending ? <span role="status" aria-label={loading} className="fl-unseen" /> : null}
            <Rows {...props} rows={shown.data ?? []} next={shown.next} onTurn={() => whole.current?.focus()} />
          </>
        )}
      </div>
      {props.detail ? <Detail detail={props.detail} rows={shown.data ?? []} rowId={props.rowId} prefix={props.prefix} /> : null}
    </PartBoundary>
  )
}

export function DataTable<Row extends object>(props: DataTableProps<Row>) {
  const { name, columns, filters, answer, prefix } = props
  const { pathname } = useLocation()
  const [hidden, setHidden] = useHiddenColumns(name)
  const [filled, setFilled] = useState(true)
  if (answer.data && filled !== answer.data.length > 0) setFilled(!filled)
  const choice = columns.some((column) => column.optional) && filled && !(answer.error && !answer.data)
  return (
    <>
      {filters || choice ? (
        <div className="fl-table-tools">
          {filters ? <FilterBar filters={filters} prefix={prefix} /> : null}
          {choice ? <ColumnChoice columns={columns} hidden={hidden} onChange={setHidden} /> : null}
        </div>
      ) : null}
      <Answer key={`${pathname} ${name}`} {...props} hidden={hidden} />
    </>
  )
}
