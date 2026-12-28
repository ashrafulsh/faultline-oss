import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useEffect, useEffectEvent, useState } from 'react'
import { getEventSource, getGetEventSourceQueryKey, useGetEventSource, type EventSource, type SourceRejection } from '../../target/generated/intake'
import { asFailure, Button, StateView, When } from '../ui'
import { isSnmp, REASONS } from './words'

const PATIENCE = 60_000
const BETWEEN_READS = 2_000

function Rejected({ rejection }: { rejection: SourceRejection }) {
  return (
    <p>
      A message was rejected at <When at={rejection.at} />. {REASONS[rejection.reason]}
    </p>
  )
}

const HINTS = {
  SNMP: {
    now: 'Make the device send something now, for example its test trap.',
    never: 'Look at the address and port that the device sends to: UDP port 1162, or 162 when your network translates it.',
  },
  SYSLOG_TLS: {
    now: 'Make the device send a line now, for example by saving its configuration.',
    never:
      'Look at the address and port that the device sends to: TCP port 6514. Its certificate must be signed by the authority above, be valid now and carry the common name above. The device must also trust the certificate of Faultline.',
  },
  SYSLOG_UDP: {
    now: 'Make the device send a line now, for example by saving its configuration.',
    never:
      'Look at the address and port that the device sends to: UDP port 5514, or 514 when your network translates it. The host name in its lines and the address it sends from must be the ones above.',
  },
  VES: {
    now: 'Make the device send something now. Many send a heartbeat by themselves.',
    never: 'Look at the address, user name and password on the device: they must be the ones above. The device must also trust the certificate of Faultline.',
  },
}

function Waiting({ before }: { before: EventSource }) {
  const [isOver, setIsOver] = useState(false)
  const isNew = (now: EventSource | undefined) => now !== undefined && now.lastEventAt !== before.lastEventAt
  const { data = before, error, refetch } = useGetEventSource<EventSource, Error>(before.id, {
    query: { enabled: !isOver, refetchInterval: ({ state }) => (isNew(state.data as EventSource | undefined) ? false : BETWEEN_READS), staleTime: 0 },
  })
  const lookOnceMore = useEffectEvent(async () => {
    await refetch()
    setIsOver(true)
  })
  useEffect(() => {
    const timer = setTimeout(() => void lookOnceMore(), PATIENCE)
    return () => {
      clearTimeout(timer)
    }
  }, [])
  if (isNew(data) && data.lastEventAt) {
    return (
      <StateView kind="empty" title="Event received">
        <p>
          Faultline accepted a message of this device at <When at={data.lastEventAt} />.
        </p>
      </StateView>
    )
  }
  if (error) return <StateView kind="error" title="The test stopped" failure={asFailure(error)} />
  const hint = HINTS[isSnmp(before.channel) ? 'SNMP' : before.channel]
  const rejection = data.lastRejection?.at === before.lastRejection?.at ? null : data.lastRejection
  return (
    <StateView kind="empty" title={isOver ? 'Nothing was accepted within a minute' : 'Waiting for an event of this device'}>
      {rejection ? <Rejected rejection={rejection} /> : null}
      {isOver ? null : <p>{hint.now}</p>}
      {isOver && !rejection ? <p>{hint.never}</p> : null}
    </StateView>
  )
}

export function TestSource({ source: { id, enabled } }: { source: EventSource }) {
  const client = useQueryClient()
  const [run, setRun] = useState<{ before: EventSource; number: number }>()
  const start = useMutation({
    mutationFn: () => client.fetchQuery({ queryKey: getGetEventSourceQueryKey(id), queryFn: () => getEventSource(id), staleTime: 0 }),
    onSuccess: (before) => {
      setRun({ before, number: (run?.number ?? 0) + 1 })
    },
  })
  if (!enabled) return null
  return (
    <section aria-label="Test" className="fl-steps">
      <Button
        loading={start.isPending}
        onClick={() => {
          start.mutate()
        }}
      >
        {run ? 'Test again' : 'Test'}
      </Button>
      <div role="status">
        {start.error ? <StateView kind="error" title="The test did not start" failure={asFailure(start.error)} /> : null}
        {run ? <Waiting key={run.number} before={run.before} /> : null}
      </div>
    </section>
  )
}
