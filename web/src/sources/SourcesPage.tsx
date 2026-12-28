import { createEventSource, useGetEventSource, useListEventSources, type EventSource, type EventSourcePage, type NewEventSource } from '../../target/generated/intake'
import { useChanged, useSendOnce } from '../resources/network'
import { ROWS } from '../resources/words'
import { useSession } from '../session/session'
import { Button, DataTable, FormPage, PageHeader, Tabs, useAddress, type Column } from '../ui'
import { AuthorityList, NewAuthority } from './Authorities'
import { SourceDetail } from './SourceDetail'
import { SourceFields, writtenOf, type Typed } from './SourceFields'
import { CHANNELS, INTAKE, STATES, stateOf, TRUST } from './words'

const BETWEEN_READS = 10_000

const COLUMNS: Column<EventSource>[] = [
  { name: 'name', title: 'Name', type: 'text', value: ({ name }) => name },
  { name: 'state', title: 'State', type: 'state', width: 190, states: STATES, value: stateOf },
  { name: 'last', title: 'Last event', type: 'time', width: 210, value: ({ lastEventAt }) => lastEventAt },
  { name: 'rate', title: 'Per minute', type: 'amount', value: ({ eventsPerMinute }) => eventsPerMinute },
  { name: 'trust', title: 'Trust', type: 'state', width: 120, states: TRUST, value: ({ trust }) => trust },
  { name: 'channel', title: 'Kind', type: 'text', width: 120, value: ({ channel }) => CHANNELS[channel] },
]

function useApart() {
  const id = useAddress().read('open') ?? ''
  const { data, error, isPending } = useGetEventSource<EventSource, Error>(id, { query: { enabled: id !== '', refetchInterval: BETWEEN_READS } })
  return { row: data, error, isPending }
}

function List() {
  const cursor = useAddress().read('cursor')
  const { data, ...answer } = useListEventSources<EventSourcePage, Error>({ limit: ROWS, ...(cursor ? { cursor } : {}) }, { query: { refetchInterval: BETWEEN_READS } })
  return (
    <DataTable
      name="sources"
      label="Event sources"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS}
      rowId={({ id }) => id}
      next={data?.nextCursor ?? undefined}
      detail={{ title: ({ name }) => name, body: (listed) => <SourceDetail listed={listed} />, apart: useApart() }}
      empty={{ title: 'No event sources yet', next: <p>Faultline accepts events only from devices that stand here. Add the first one.</p> }}
    />
  )
}

function NewSource() {
  const { change } = useAddress()
  const changed = useChanged(INTAKE)
  const create = useSendOnce((wanted: NewEventSource, headers) => createEventSource(wanted, { headers }), JSON.stringify)
  return (
    <>
      <PageHeader
        title="Add event source"
        action={
          <Button
            onClick={() => {
              change({ new: undefined })
            }}
          >
            Show the list
          </Button>
        }
      >
        <p className="fl-muted fl-under-title">A device that may send events. Everything from other senders is kept apart and never becomes an alarm.</p>
      </PageHeader>
      <section aria-label="Event source">
        <FormPage<Typed>
          submit="Add event source"
          saved="Event source added."
          initial={{ channel: 'SNMP_TRAP', enabled: true, syslog: { zone: 'UTC' }, tls: { zone: 'UTC' } }}
          onSave={async (typed) => {
            const made = await create.mutateAsync(writtenOf(typed))
            await changed()
            change({ new: undefined, open: made.id })
          }}
        >
          <SourceFields />
        </FormPage>
      </section>
    </>
  )
}

export function SourcesPage() {
  const { read, change } = useAddress()
  const mayHoldAuthorities = useSession().permissions.includes('credential:manage')
  const isOfAuthorities = mayHoldAuthorities && read('view') === 'authorities'
  if (read('new')) return isOfAuthorities ? <NewAuthority /> : <NewSource />
  return (
    <>
      <PageHeader
        title="Event sources"
        action={
          <Button
            type="primary"
            onClick={() => {
              change({ new: 'yes', open: undefined })
            }}
          >
            {isOfAuthorities ? 'Add authority' : 'Add event source'}
          </Button>
        }
      />
      {mayHoldAuthorities ? (
        <Tabs
          destroyOnHidden
          activeKey={isOfAuthorities ? 'authorities' : 'sources'}
          onChange={(view) => {
            change({ view: view === 'authorities' ? view : undefined, open: undefined, tab: undefined })
          }}
          items={[
            { key: 'sources', label: 'Devices', children: <List /> },
            { key: 'authorities', label: 'Certificate authorities', children: <AuthorityList /> },
          ]}
        />
      ) : (
        <List />
      )}
    </>
  )
}
