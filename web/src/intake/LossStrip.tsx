import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { listLosses } from '../../target/generated/intake'
import { Amount, ClockTime, Notice } from '../ui'
import { sumUp } from './words'

const HOUR = 3_600_000
const BETWEEN_LOOKS = 30_000

function Between({ from, to }: { from: string; to: string }) {
  return (
    <>
      <ClockTime at={from} /> and <ClockTime at={to} />
    </>
  )
}

export function LossStrip() {
  const { data, isError, dataUpdatedAt, errorUpdatedAt } = useQuery({
    queryKey: ['losses-of-the-last-hour'],
    queryFn: ({ signal }) => {
      const now = Date.now()
      return listLosses({ from: new Date(now - HOUR).toISOString(), to: new Date(now + BETWEEN_LOOKS).toISOString() }, { signal })
    },
    refetchInterval: BETWEEN_LOOKS,
  })
  const recent = data?.length ? data.filter(({ to }) => Date.parse(to) >= Math.max(dataUpdatedAt, errorUpdatedAt) - HOUR) : []
  if (recent.length === 0) return isError ? <Notice action={null}>Faultline cannot say at the moment whether events were lost.</Notice> : null
  const { count, sources, span, gap, gaps, isUnowned, isCut } = sumUp(recent)
  return (
    <Notice danger action={<Link to="/admin/intake">See details</Link>}>
      {span ? (
        <>
          {isCut ? 'At least ' : ''}
          <Amount value={count} /> {count === 1 ? 'event' : 'events'} {sources > 0 ? `from ${isCut ? 'at least ' : ''}${String(sources)} ${sources === 1 ? 'source' : 'sources'} ` : ''}
          {count === 1 ? 'was' : 'were'} lost between <Between {...span} />.{' '}
        </>
      ) : null}
      {gap ? (
        <>
          {gaps === 1 ? 'Events between ' : `Faultline did not listen ${String(gaps)} times, for a while, between `}
          <Between {...gap} />{gaps === 1 ? ' may be missing. Number unknown. ' : '. Events may be missing. Number unknown. '}
        </>
      ) : null}
      {isUnowned ? 'Some events may have been lost before Faultline could tell whose they were. ' : null}
      {isError ? (
        <>
          Known at <ClockTime at={new Date(dataUpdatedAt).toISOString()} />.
        </>
      ) : null}
    </Notice>
  )
}
