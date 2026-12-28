import { useListQuarantine, type QuarantinedEvent, type QuarantinedEventPage, type QuarantinedEventReason, type SourceChannel } from '../../target/generated/intake'
import { ROWS } from '../resources/words'
import { CHANNELS, engineOf, isSyslog } from '../sources/words'
import { DataTable, Facts, FilterBar, PageHeader, plain, StateView, useAddress, When, type Column, type Filter } from '../ui'
import { EngineHolder, isEngine } from './EngineHolder'

const BETWEEN_READS = 10_000

const REASONS: Record<QuarantinedEventReason, string> = {
  UNKNOWN_ENGINE: 'Nobody registered its engine ID',
  UNKNOWN_USER: 'The engine ID is registered, the user is not',
  UNREGISTERED: 'Nobody registered its address and community',
  ADDRESS_MISMATCH: 'Its host name is registered at another address',
}

const UNREGISTERED: Partial<Record<SourceChannel, string>> = {
  SYSLOG_UDP: 'No switched-on source has its host name and address',
  SYSLOG_TLS: 'No switched-on source has the name in its certificate',
}

const NAMES: Partial<Record<SourceChannel, string>> = { SYSLOG_UDP: 'Host name', SYSLOG_TLS: 'Name in its certificate' }

function why({ channel, reason }: QuarantinedEvent) {
  return (reason === 'UNREGISTERED' && UNREGISTERED[channel]) || REASONS[reason]
}

function textOf(hex: string) {
  const bytes = Uint8Array.from(hex.match(/../g) ?? [], (pair) => Number.parseInt(pair, 16))
  return plain(new TextDecoder().decode(bytes))
}

const COLUMNS: Column<QuarantinedEvent>[] = [
  { name: 'received', title: 'Received', type: 'time', width: 210, value: ({ receivedAt }) => receivedAt },
  { name: 'address', title: 'Address', type: 'text', width: 170, value: ({ address }) => address },
  { name: 'identity', title: 'Calls itself', type: 'text', value: ({ identity }) => identity },
  { name: 'reason', title: 'Why it is here', type: 'text', width: 320, value: why },
  { name: 'channel', title: 'Kind', type: 'text', width: 100, value: ({ channel }) => CHANNELS[channel] },
]

const LOOK_UP: Filter[] = [{ type: 'search', name: 'engine', label: 'Who holds this engine ID?' }]

function Detail({ event }: { event: QuarantinedEvent }) {
  const { receivedAt, address, channel, identity, sample } = event
  const [engine = ''] = identity.split('/')
  return (
    <>
      <Facts facts={{ Received: <When at={receivedAt} />, Address: address, Kind: CHANNELS[channel], [NAMES[channel] ?? 'Engine ID and user']: identity, Why: why(event) }} />
      {isEngine(engine) && channel === 'SNMP_TRAP' ? <EngineHolder engine={engine} /> : null}
      <section aria-label="First bytes" className="fl-need">
        <h3>First bytes of the message</h3>
        {sample ? <p className="fl-figures fl-long-text">{isSyslog(channel) ? textOf(sample) : sample}</p> : <p>Not kept, because a message of version 2c carries its community in clear text.</p>}
      </section>
    </>
  )
}

export function QuarantinePage() {
  const { read } = useAddress()
  const cursor = read('cursor')
  const engine = engineOf(read('engine') ?? '')
  const { data, ...answer } = useListQuarantine<QuarantinedEventPage, Error>({ limit: ROWS, ...(cursor ? { cursor } : {}) }, { query: { refetchInterval: BETWEEN_READS } })
  return (
    <>
      <PageHeader title="Quarantine">
        <p className="fl-muted fl-under-title">Messages of senders that no operator registered, kept for 30 days. At most 10 for each address and minute are written down.</p>
      </PageHeader>
      <div className="fl-table-tools">
        <FilterBar filters={LOOK_UP} />
      </div>
      {engine === '' ? null : isEngine(engine) ? <EngineHolder key={engine} engine={engine} /> : <StateView kind="empty" title="An engine ID has 10 to 64 hex digits" />}
      <DataTable
        name="quarantine"
        label="Quarantined messages"
        answer={{ data: data?.items, ...answer }}
        columns={COLUMNS}
        rowId={({ id }) => id}
        next={data?.nextCursor ?? undefined}
        detail={{ title: ({ address }) => `Message from ${address}`, body: (event) => <Detail event={event} /> }}
        empty={{ title: 'Nothing is in quarantine', next: <p>Every sender is registered.</p> }}
      />
    </>
  )
}
