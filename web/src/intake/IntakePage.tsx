import { keepPreviousData, useQuery } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { listAccounting, listLosses, listUnownedMessages, useListSilentSources, type LossRecord, type SilentSource, type UnownedMessages } from '../../target/generated/intake'
import { useSession } from '../session/session'
import { Amount, asFailure, ClockTime, DataTable, FilterBar, Gauge, PageHeader, StackedBars, StateView, useAddress, type Bar, type Column, type Filter, type Series } from '../ui'
import { barsOf, BUCKETS, gapsOf, NOBODYS, RANGES, REASONS, spanOf, sumUp, type Range } from './words'

const BETWEEN_READS = 10_000
const MEBIBYTE = 1024 * 1024
const STANDARD = 'hour'

const TIME: Filter[] = [{ type: 'choice', name: 'time', label: 'Time', standard: STANDARD, options: Object.entries(RANGES).map(([value, { label }]) => ({ value, label })) }]

const LOSSES: Column<LossRecord>[] = [
  { name: 'from', title: 'From', type: 'time', width: 210, value: ({ from }) => from },
  { name: 'to', title: 'To', type: 'time', width: 210, value: ({ to }) => to },
  { name: 'source', title: 'Source', type: 'text', width: 220, value: ({ sourceId, sourceName }) => sourceName ?? (sourceId ? 'A removed source' : 'Any source') },
  { name: 'reason', title: 'Why', type: 'text', value: ({ reason }) => REASONS[reason] },
  { name: 'count', title: 'Lost', type: 'amount', value: ({ count }) => count },
]

const SILENT: Column<SilentSource>[] = [
  { name: 'name', title: 'Source', type: 'text', value: ({ name }) => name },
  { name: 'last', title: 'Last heard', type: 'time', width: 210, value: ({ lastSeenAt }) => lastSeenAt },
  { name: 'since', title: 'Called silent', type: 'time', width: 210, value: ({ since }) => since },
]

function useOver<Answer>(name: string, range: Range, read: (span: { from: string; to: string }, signal: AbortSignal) => Promise<Answer>) {
  return useQuery({
    queryKey: ['intake', name, range.hours],
    queryFn: async ({ signal }) => {
      const span = spanOf(range, Date.now())
      return { span, minutes: range.minutes, said: range.said, content: await read(span, signal) }
    },
    refetchInterval: BETWEEN_READS,
    placeholderData: keepPreviousData,
  })
}

function Part({ title, about, children }: { title: string; about?: ReactNode; children: ReactNode }) {
  return (
    <section aria-label={title} className="fl-part">
      <h2>{title}</h2>
      {about ? <p className="fl-muted">{about}</p> : null}
      {children}
    </section>
  )
}

interface Shown {
  bars: Bar[]
  minutes: number
}

function Chart({ answer, series, alarming, empty }: { answer: { data: Shown | undefined; error: Error | null; dataUpdatedAt: number; refetch: () => unknown }; series: Series[]; alarming: string; empty: string }) {
  const { data, error, dataUpdatedAt, refetch } = answer
  if (!data && error) return <StateView kind="error" title="The counts cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the counts" />
  return (
    <>
      {error ? <StateView kind="old" since={new Date(dataUpdatedAt).toISOString()} failure={asFailure(error)} onRetry={refetch} /> : null}
      {data.bars.every(({ values, isUnsure }) => !isUnsure && Object.values(values).every((value) => value === 0)) ? (
        <StateView kind="empty" title={empty} />
      ) : (
        <StackedBars label="Messages by what became of them" series={series} bars={data.bars} minutes={data.minutes} alarming={alarming} />
      )}
    </>
  )
}

function verdictOf(losses: LossRecord[], said: string) {
  const { count, span, gap, isUnowned, isCut } = sumUp(losses)
  if (span && count > 0) {
    return (
      <span className="fl-danger">
        {isCut ? 'At least ' : ''}
        <Amount value={count} /> {count === 1 ? 'event was' : 'events were'} lost in the {said}.{gap || isUnowned ? ' More may be missing.' : ''}
      </span>
    )
  }
  if (gap || isUnowned) return <span className="fl-danger">Events may be missing in the {said}. Nobody knows how many.</span>
  return `Nothing was lost in the ${said}.`
}

function OfTheOperator({ range }: { range: Range }) {
  const counts = useOver('counts', range, (span, signal) => listAccounting(span, { signal }))
  const losses = useOver('losses', range, (span, signal) => listLosses(span, { signal }))
  const silent = useListSilentSources<SilentSource[], Error>({ query: { refetchInterval: BETWEEN_READS } })
  const waiting = counts.data?.content.reduce((total, { spooled }) => total + spooled, 0) ?? 0
  return (
    <>
      {losses.data ? (
        <p className="fl-verdict">
          {losses.error ? (
            <>
              Known at <ClockTime at={new Date(losses.dataUpdatedAt).toISOString()} />:{' '}
            </>
          ) : null}
          {verdictOf(losses.data.content, losses.data.said)}
        </p>
      ) : null}
      {waiting > 0 ? (
        <p>
          <Amount value={waiting} /> {waiting === 1 ? 'event' : 'events'} of the {counts.data?.said} {waiting === 1 ? 'waits' : 'wait'} on the disk until Kafka takes {waiting === 1 ? 'it' : 'them'}. Nothing of this is lost.
        </p>
      ) : null}
      <Part title="What became of the messages">
        <Chart
          answer={{ ...counts, data: counts.data && { bars: barsOf(counts.data.content, BUCKETS, counts.data.span, counts.data.minutes, gapsOf(losses.data?.content ?? [])), minutes: counts.data.minutes } }}
          series={BUCKETS}
          alarming="dropped"
          empty="No device sent anything in this time"
        />
      </Part>
      <Part title="Losses" about="Without a number, events may be missing and nobody knows how many. The newest 1,000 of the chosen time are shown.">
        <DataTable
          name="losses"
          prefix="losses"
          label="Losses"
          answer={{ ...losses, data: losses.data?.content }}
          columns={LOSSES}
          rowId={({ id }) => id}
          empty={{ title: 'Nothing was lost in this time' }}
        />
      </Part>
      <Part title="Silent sources" about="Nothing came from them for three times their usual interval. The first 200 are shown.">
        <DataTable name="silent" prefix="silent" label="Silent sources" answer={silent} columns={SILENT} rowId={({ sourceId }) => sourceId} empty={{ title: 'Every expected source was heard' }} />
      </Part>
    </>
  )
}

function Disk({ spool: { bytes, mostBytes, lanes } }: { spool: UnownedMessages['spool'] }) {
  const full = Math.round(mostBytes / MEBIBYTE).toLocaleString('en-US')
  const used = Math.ceil(bytes / MEBIBYTE).toLocaleString('en-US')
  return (
    <>
      <Gauge label="Disk for waiting events" value={bytes} most={mostBytes} text={bytes === 0 ? `Empty, room for ${full} MiB` : `${used} MiB of ${full} MiB used`} />
      {lanes > 0 ? (
        <p>
          <Amount value={lanes} /> {lanes === 1 ? 'device sends' : 'devices send'} more than {lanes === 1 ? 'its' : 'their'} share and {lanes === 1 ? 'waits' : 'wait'} here.
        </p>
      ) : null}
    </>
  )
}

function OfThePlatform({ range }: { range: Range }) {
  const unowned = useOver('unowned', range, (span, signal) => listUnownedMessages(span, { signal }))
  const { data } = unowned
  const thrown = data?.content.minutes.reduce((total, { droppedByTheSystem }) => total + droppedByTheSystem, 0) ?? 0
  return (
    <>
      {data ? (
        <p className="fl-verdict">
          {thrown === 0 ? (
            `The system threw nothing away in the ${data.said}.`
          ) : (
            <span className="fl-danger">
              The system threw <Amount value={thrown} /> {thrown === 1 ? 'message' : 'messages'} away in the {data.said}, before Faultline could tell whose {thrown === 1 ? 'it was' : 'they were'}.
            </span>
          )}
        </p>
      ) : null}
      <Part title="Messages that belong to no operator">
        <Chart
          answer={{ ...unowned, data: data && { bars: barsOf(data.content.minutes, NOBODYS, data.span, data.minutes), minutes: data.minutes } }}
          series={NOBODYS}
          alarming="droppedByTheSystem"
          empty="There were none in this time"
        />
      </Part>
      {data ? (
        <Part title="Disk for waiting events" about="Events of all operators wait here while Kafka is away.">
          <Disk spool={data.content.spool} />
        </Part>
      ) : null}
    </>
  )
}

export function IntakePage() {
  const { read } = useAddress()
  const { permissions } = useSession()
  const range = RANGES[read('time') ?? STANDARD] ?? RANGES[STANDARD]
  return (
    <>
      <PageHeader title="Intake">
        <p className="fl-muted fl-under-title">Every message that devices sent, and what became of it. The counts are at most 20 seconds old.</p>
      </PageHeader>
      <div className="fl-table-tools">
        <FilterBar filters={TIME} />
      </div>
      {range && permissions.includes('alarm:read') ? <OfTheOperator range={range} /> : null}
      {range && permissions.includes('quarantine:manage') ? <OfThePlatform range={range} /> : null}
    </>
  )
}
