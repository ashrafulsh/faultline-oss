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
  const { data } = useQuery({
    queryKey: ['losses-of-the-last-hour'],
    queryFn: ({ signal }) => {
      const now = Date.now()
      return listLosses({ from: new Date(now - HOUR).toISOString(), to: new Date(now + BETWEEN_LOOKS).toISOString() }, { signal })
    },
    refetchInterval: BETWEEN_LOOKS,
  })
  if (!data?.length) return null
  const { count, sources, span, gap, isUnowned } = sumUp(data)
  return (
    <Notice danger action={<Link to="/admin/intake">See details</Link>}>
      {span ? (
        <>
          <Amount value={count} /> {count === 1 ? 'event' : 'events'} {sources > 0 ? `from ${String(sources)} ${sources === 1 ? 'source' : 'sources'} ` : ''}
          {count === 1 ? 'was' : 'were'} lost between <Between {...span} />.{' '}
        </>
      ) : null}
      {gap ? (
        <>
          Events between <Between {...gap} /> may be missing. Number unknown.{' '}
        </>
      ) : null}
      {isUnowned ? 'Some events may have been lost before Faultline could tell whose they were.' : null}
    </Notice>
  )
}
