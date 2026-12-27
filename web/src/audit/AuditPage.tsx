import { useMutation } from '@tanstack/react-query'
import {
  getExportAuditEventsUrl,
  useListAuditEvents,
  verifyAuditChain,
  type AuditEvent,
  type AuditPage as Entries,
  type AuditVerdict,
  type ExportAuditEventsParams,
} from '../../target/generated/audit'
import { download } from '../api/request'
import { useSession } from '../session/session'
import { Amount, asFailure, Button, DataTable, Difference, Facts, Flex, IdText, PageHeader, startOfDay, StateView, useAddress, useSettings, When, type Column, type Filter } from '../ui'

type Service = Parameters<typeof verifyAuditChain>[0]

const ROWS = 50
const FIRST: Service = 'inventory'
const SERVICES = [
  { value: 'inventory', label: 'Inventory' },
  { value: 'fault', label: 'Fault' },
  { value: 'intake', label: 'Intake' },
] satisfies { value: Service; label: string }[]

const ACTIONS: Record<string, string> = {
  'access.denied': 'Access refused',
  'credential-profile.changed': 'Credential profile changed',
  'credential-profile.created': 'Credential profile added',
  'credential-profile.removed': 'Credential profile removed',
  'credential-profile.rotation-started': 'Change of a login started',
  'credential-profile.rotation-ended': 'Change of a login ended',
  'dead-letters.replay-asked': 'Asked to send messages again',
  'engine-owner.removed': 'Engine ID taken from a source',
  'event-source.changed': 'Event source changed',
  'event-source.created': 'Event source added',
  'event-source.engine-time-reset': 'Engine time of a source reset',
  'event-source.removed': 'Event source removed',
  'inventory.imported': 'File imported',
  'relation.created': 'Two resources joined',
  'relation.removed': 'Two resources parted',
  'resource.changed': 'Resource changed',
  'resource.created': 'Resource added',
  'resource.dependencies-set': 'Needs of a resource set',
  'resource.removed': 'Resource removed',
  'service.changed': 'Service changed',
  'service.created': 'Service added',
  'service.dependencies-set': 'Needs of a service set',
  'service.removed': 'Service removed',
  'tenant.address-ranges-set': 'Address ranges of an operator set',
  'tenant.created': 'Operator added',
  'tenant.settings-changed': 'Settings changed',
  'tenant.status-changed': 'Operator status changed',
}

const FILTERS: Filter[] = [
  { type: 'choice', name: 'service', label: 'Service', options: SERVICES, standard: FIRST },
  { type: 'day', name: 'from', label: 'From day' },
  { type: 'day', name: 'to', label: 'To day' },
  { type: 'choice', name: 'action', label: 'Action', options: Object.entries(ACTIONS).map(([value, label]) => ({ value, label })) },
  { type: 'search', name: 'actor', label: 'Sign-in name' },
  { type: 'search', name: 'objectId', label: 'Object' },
]

const COLUMNS: Column<AuditEvent>[] = [
  { name: 'at', title: 'Time', type: 'time', width: 210, value: (entry) => entry.at },
  { name: 'actor', title: 'Person', type: 'text', width: 200, value: personOf },
  { name: 'action', title: 'Action', type: 'text', value: wordOf },
  { name: 'type', title: 'Kind of object', type: 'text', width: 150, value: (entry) => entry.objectType },
  { name: 'object', title: 'Object', type: 'id', width: 210, value: (entry) => entry.objectId },
  { name: 'address', title: 'Address', type: 'text', width: 150, optional: true, value: (entry) => entry.actorAddress },
  { name: 'seq', title: 'Number', type: 'amount', value: (entry) => entry.seq },
]

function personOf({ actorName, actorId }: AuditEvent) {
  return actorName ?? actorId
}

function wordOf({ action }: AuditEvent) {
  return ACTIONS[action] ?? action
}

function Entry({ entry }: { entry: AuditEvent }) {
  return (
    <>
      <Facts
        facts={{
          Time: <When at={entry.at} />,
          Person: personOf(entry) ?? 'Nobody, the service did it',
          ...(entry.actorAddress ? { Address: entry.actorAddress } : {}),
          [`Object (${entry.objectType})`]: <IdText id={entry.objectId} whole />,
          ...(entry.reason ? { Reason: entry.reason } : {}),
          'Number in the chain': entry.seq === null ? 'Sealed in a moment' : <Amount value={entry.seq} />,
          ...(entry.traceId ? { 'Trace id': <IdText id={entry.traceId} whole /> } : {}),
        }}
      />
      {(entry.before ?? entry.after) ? <Difference before={entry.before} after={entry.after} /> : null}
    </>
  )
}

async function verify(service: Service, after = 0, before = 0): Promise<AuditVerdict> {
  const answer = await verifyAuditChain(service, { after })
  const checked = before + answer.checked
  return answer.next === null ? { ...answer, checked } : verify(service, answer.next, checked)
}

function Verdict({ verdict }: { verdict: AuditVerdict }) {
  const { ok, checked, firstBadSeq, unsealedTooLong } = verdict
  const entries = (count: number) => (
    <>
      <Amount value={count} /> {count === 1 ? 'entry' : 'entries'}
    </>
  )
  if (ok) {
    return (
      <p role="status" className="fl-result fl-tone-good">
        Chain is intact, {entries(checked)}.
      </p>
    )
  }
  return (
    <p role="alert" className="fl-result fl-danger">
      {firstBadSeq === null ? null : (
        <>
          Chain is broken at number <Amount value={firstBadSeq} />.{' '}
          {checked > 0 ? <>The {entries(checked)} before it are as they were written. </> : null}
        </>
      )}
      {unsealedTooLong > 0 ? <>Without a seal for more than a minute: {entries(unsealedTooLong)}.</> : null}
    </p>
  )
}

function Actions({ service, wish }: { service: Service; wish: ExportAuditEventsParams }) {
  const check = useMutation({ mutationFn: () => verify(service) })
  const save = useMutation({ mutationFn: () => download(getExportAuditEventsUrl(service, wish), `audit-${service}.csv`) })
  const { tenant } = useSession()
  const buttons = (
    <Flex wrap gap="small">
      <Button
        loading={save.isPending}
        onClick={() => {
          save.mutate()
        }}
      >
        Save as CSV
      </Button>
      <Button
        type="primary"
        loading={check.isPending}
        onClick={() => {
          check.mutate()
        }}
      >
        Verify chain
      </Button>
    </Flex>
  )
  return (
    <>
      <PageHeader title="Audit" action={buttons}>
        <p className="fl-muted fl-under-title">Who changed what for {tenant?.name ?? 'the platform'}. Each entry carries the hash of the one before it, so a later change can be seen.</p>
      </PageHeader>
      {check.data ? <Verdict verdict={check.data} /> : null}
      {check.error ? <StateView kind="error" title="The chain was not verified" failure={asFailure(check.error)} /> : null}
      {save.error ? <StateView kind="error" title="The entries were not saved" failure={asFailure(save.error)} /> : null}
    </>
  )
}

export function AuditPage() {
  const { read } = useAddress()
  const { zone } = useSettings()
  const service = SERVICES.find(({ value }) => value === read('service'))?.value ?? FIRST
  const day = (name: string, later: number) => startOfDay(read(name) ?? '', zone, later)
  const wish = Object.fromEntries(
    Object.entries({ from: day('from', 0), to: day('to', 1), actor: read('actor'), action: read('action'), objectId: read('objectId') }).filter(([, value]) => value),
  ) as ExportAuditEventsParams
  const cursor = read('cursor')
  const { data, ...answer } = useListAuditEvents<Entries, Error>(service, { ...wish, limit: ROWS, ...(cursor ? { cursor } : {}) })
  return (
    <>
      <Actions key={service} service={service} wish={wish} />
      <DataTable
        name="audit"
        label="Audit entries"
        answer={{ data: data?.items, ...answer }}
        columns={COLUMNS}
        filters={FILTERS}
        rowId={(entry) => entry.id}
        next={data?.nextCursor ?? undefined}
        detail={{ title: wordOf, body: (entry) => <Entry entry={entry} /> }}
        empty={{ title: 'No entries in this period.' }}
      />
    </>
  )
}
