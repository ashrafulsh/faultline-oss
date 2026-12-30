import { Button } from 'antd'
import { useState } from 'react'
import { showAmount } from './Amount'
import { DataTable, type Column } from './DataTable'
import { useSettings } from './settings'

export interface Series {
  name: string
  title: string
  ink: 'primary' | 'primary-soft' | 'edge' | 'warn' | 'danger'
}

export interface Bar {
  at: string
  values: Record<string, number>
  isUnsure?: boolean
}

interface StackedBarsProps {
  label: string
  series: Series[]
  bars: Bar[]
  minutes: number
  alarming: string
}

const MINUTE = 60_000
const HALF = 0.5
const UNSURE = 'Events may be missing'

export function roundTop(highest: number) {
  if (highest <= 2) return 2
  const power = 10 ** Math.floor(Math.log10(highest))
  return ([1, 2, 5].find((step) => step * power >= highest) ?? 10) * power
}

function totalOf({ values }: Bar, series: Series[]) {
  return series.reduce((total, { name }) => total + (values[name] ?? 0), 0)
}

export function StackedBars({ label, series, bars, minutes, alarming }: StackedBarsProps) {
  const { locale, zone } = useSettings()
  const [pointed, setPointed] = useState<string>()
  const [asTable, setAsTable] = useState(false)
  const clock = (at: number) => new Intl.DateTimeFormat('sv-SE', { timeZone: zone, hour: '2-digit', minute: '2-digit' }).format(at)
  const day = (at: number) => new Intl.DateTimeFormat('sv-SE', { timeZone: zone, dateStyle: 'short' }).format(at)
  const spanOf = (from: Bar, to: Bar) => {
    const [begin, end] = [Date.parse(from.at), Date.parse(to.at) + minutes * MINUTE]
    return day(begin) === day(end) ? `${clock(begin)} to ${clock(end)}` : `${day(begin)} ${clock(begin)} to ${day(end)} ${clock(end)}`
  }
  const one = bars.find(({ at }) => at === pointed)
  const [first, last] = [bars[0], bars.at(-1)]
  if (!first || !last) return null
  const isAnyUnsure = bars.some(({ isUnsure }) => isUnsure)
  const top = roundTop(Math.max(...bars.map((bar) => totalOf(bar, series))))
  const amountOf = (name: string) => (one ? [one] : bars).reduce((total, { values }) => total + (values[name] ?? 0), 0)
  const columns: Column<Bar>[] = [
    { name: 'at', title: 'From', type: 'time', width: 210, value: ({ at }) => at },
    ...series.map(({ name, title }): Column<Bar> => ({ name, title, type: 'amount', width: 160, value: ({ values }) => values[name] })),
    ...(isAnyUnsure ? [{ name: 'unsure', title: 'Counts', type: 'text', width: 200, value: ({ isUnsure }) => (isUnsure ? UNSURE : 'Complete') } satisfies Column<Bar>] : []),
  ]
  return (
    <figure className="fl-chart" aria-label={label}>
      <div className="fl-chart-head">
        <figcaption>{one ? `${spanOf(one, one)}${one.isUnsure ? `, ${UNSURE.toLowerCase()}` : ''}` : `${spanOf(first, last)}, all together`}</figcaption>
        <Button
          type="link"
          onClick={() => {
            setAsTable(!asTable)
          }}
        >
          {asTable ? 'Show as chart' : 'Show as table'}
        </Button>
      </div>
      <ul className="fl-legend">
        {series.map(({ name, title, ink }) => (
          <li key={name}>
            <span className={`fl-swatch fl-ink-${ink}`} aria-hidden />
            {title} <strong className="fl-figures">{showAmount(amountOf(name), locale)}</strong>
          </li>
        ))}
        {isAnyUnsure ? (
          <li>
            <span className="fl-swatch fl-unsure" aria-hidden />
            {UNSURE}
          </li>
        ) : null}
      </ul>
      {asTable ? (
        <DataTable
          name="bars"
          prefix="bars"
          label={label}
          answer={{ data: bars.toReversed(), error: null, isPending: false, dataUpdatedAt: 0, refetch: () => undefined }}
          columns={columns}
          rowId={({ at }) => at}
          empty={{ title: 'Nothing came' }}
        />
      ) : (
        <div className="fl-plot" aria-hidden>
          <span className="fl-scale fl-figures">
            {[top, top * HALF, 0].map((value) => (
              <span key={value}>{showAmount(value, locale)}</span>
            ))}
          </span>
          <div
            className="fl-bars"
            onPointerLeave={() => {
              setPointed(undefined)
            }}
          >
            {bars.map((bar) => (
              <div
                key={bar.at}
                className={`fl-bar${bar.at === pointed ? ' fl-pointed' : ''}${(bar.values[alarming] ?? 0) > 0 ? ' fl-marked' : ''}${bar.isUnsure ? ' fl-unsure' : ''}`}
                onPointerEnter={() => {
                  setPointed(bar.at)
                }}
              >
                {series.map(({ name, ink }) => {
                  const value = bar.values[name] ?? 0
                  return value > 0 ? <span key={name} className={`fl-ink-${ink}`} style={{ height: `${String((value / top) * 100)}%` }} /> : null
                })}
              </div>
            ))}
          </div>
          <span className="fl-span fl-figures">
            <span>{clock(Date.parse(first.at))}</span>
            <span>{clock(Date.parse(bars[Math.floor(bars.length * HALF)]?.at ?? first.at))}</span>
            <span>{clock(Date.parse(last.at) + minutes * MINUTE)}</span>
          </span>
        </div>
      )}
    </figure>
  )
}
