import { useMutation } from '@tanstack/react-query'
import { getEventSource, removeEventSource, replaceEventSource, resetEngineTime, useGetEventSource, useListSourceAuthorities, type EventSource, type SourceAuthorityList } from '../../target/generated/intake'
import { useChanged, useSendOnce } from '../resources/network'
import { ConfirmAction, Facts, Flex, FormField, FormPage, IdText, Input, StatusTag, Tabs, useAddress, When } from '../ui'
import { SourceFields, typedOf, writtenOf, type Typed } from './SourceFields'
import { TestSource } from './TestSource'
import { VesLogin } from './VesLogin'
import { INTAKE, matching, REASONS, rejectionOf, STATES, stateOf, TRUST } from './words'

const NOT_YET = 'Not yet'

function Users({ source: { channel, users } }: { source: EventSource }) {
  if (users.length === 0) return null
  const isInform = channel === 'SNMP_INFORM'
  return (
    <section aria-label="Users of the device" className="fl-need">
      <h3>{users.length > 1 ? 'The login changes' : 'User on the device'}</h3>
      {users.length > 1 ? <p>Both users are good now. Give the device the new user with the new passphrases.</p> : null}
      {isInform ? <p>Faultline makes this name. The device has to use it, because it tells whose informs these are.</p> : null}
      <ul className="fl-lines">
        {users.map(({ generation, userName, seenAt }) => (
          <li key={generation}>
            {users.length > 1 ? <span className="fl-muted">{generation === 'NEXT' ? 'New user ' : 'Old user '}</span> : null}
            <IdText id={userName} whole />
            {users.length > 1 ? (
              <p>
                <span className="fl-muted">Seen with it: </span>
                {seenAt ? <When at={seenAt} /> : NOT_YET}
              </p>
            ) : null}
          </li>
        ))}
      </ul>
    </section>
  )
}

function Steps({ source }: { source: EventSource }) {
  const { id, name, version, engineId } = source
  const { change: go } = useAddress()
  const changed = useChanged(INTAKE)
  const reset = useSendOnce(
    (_wanted: string, headers) => resetEngineTime(id, { headers }),
    (wanted) => wanted,
  )
  const remove = useMutation({
    mutationFn: () => removeEventSource(id, matching(version)),
    onSuccess: () => {
      go({ open: undefined, tab: undefined }, { keepPlace: true, replace: true })
    },
    onSettled: changed,
  })
  return (
    <Flex wrap gap="small" className="fl-steps">
      {engineId ? (
        <ConfirmAction
          action="Reset engine time"
          object={name}
          effect="Do this after the device was swapped or reset. Recorded old messages of this device could be accepted once."
          onConfirm={async () => {
            await reset.mutateAsync(id)
            await changed()
          }}
        />
      ) : null}
      <ConfirmAction action="Remove source" object={name} effect="Its events are no longer accepted. The device can be registered again." onConfirm={() => remove.mutateAsync()} />
    </Flex>
  )
}

function Details({ source }: { source: EventSource }) {
  const rejection = rejectionOf(source)
  const { lastEventAt, eventsPerMinute, trust, engineId, informEngineId, v2cAddress, syslog, tls } = source
  const authorities = useListSourceAuthorities<SourceAuthorityList, Error>({ query: { enabled: tls !== null } }).data?.items
  return (
    <>
      <Facts
        facts={{
          State: <StatusTag state={stateOf(source)} states={STATES} />,
          'Last event': lastEventAt ? <When at={lastEventAt} /> : NOT_YET,
          'Events per minute': eventsPerMinute,
          Trust: <StatusTag state={trust} states={TRUST} />,
          ...(engineId ? { 'Engine ID': <IdText id={engineId} whole /> } : {}),
          ...(informEngineId ? { 'Engine ID of Faultline': <IdText id={informEngineId} whole /> } : {}),
          ...(v2cAddress ? { 'Version 2c from': v2cAddress } : {}),
          ...(syslog ? { 'Host name in the lines': syslog.host, Address: syslog.address, 'Time zone': syslog.zone } : {}),
          ...(tls
            ? {
                'Certificate authority': authorities ? (authorities.find(({ id }) => id === tls.authorityId)?.name ?? 'Removed. Nothing is accepted until another one is chosen.') : '',
                'Name in its certificate': tls.commonName,
                'Time zone': tls.zone,
              }
            : {}),
        }}
      />
      {rejection ? (
        <p>
          The last message was rejected at <When at={rejection.at} />. {REASONS[rejection.reason]}
        </p>
      ) : null}
      {source.ves ? <VesLogin source={source} access={source.ves} /> : null}
      <Steps source={source} />
      <TestSource source={source} />
      <Users source={source} />
    </>
  )
}

function Change({ source }: { source: EventSource }) {
  const changed = useChanged(INTAKE)
  const save = useMutation({
    mutationFn: ({ version = source.version, ...typed }: Typed) => replaceEventSource(source.id, writtenOf(typed, source.pollProfileId), matching(version)),
    onSuccess: changed,
    gcTime: 0,
  })
  return (
    <FormPage<Typed>
      submit="Save source"
      saved="Source saved."
      initial={typedOf(source)}
      onSave={(typed) => save.mutateAsync(typed)}
      onLoadNewer={async () => {
        const newer = await getEventSource(source.id)
        await changed()
        return typedOf(newer)
      }}
    >
      <FormField name="version" label="Version" hidden>
        <Input />
      </FormField>
      <SourceFields key={source.channel} source={source} />
    </FormPage>
  )
}

export function SourceDetail({ listed }: { listed: EventSource }) {
  const { data: source = listed } = useGetEventSource<EventSource, Error>(listed.id)
  const { read, change } = useAddress()
  return (
    <Tabs
      activeKey={read('tab') ?? 'details'}
      onChange={(tab) => {
        change({ tab: tab === 'details' ? undefined : tab }, { keepPlace: true, replace: true })
      }}
      items={[
        { key: 'details', label: 'Details', children: <Details source={source} /> },
        { key: 'change', label: 'Change', children: <Change source={source} /> },
      ]}
    />
  )
}
