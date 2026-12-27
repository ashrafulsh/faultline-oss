import { useState } from 'react'
import { useGetResource, useListResources, type Resource, type ResourcePage } from '../../target/generated/inventory'
import { useListSourceProfiles, type EventSource, type EventSourceChange, type SourceChannel, type SourceProfilePage } from '../../target/generated/intake'
import { choices, MOST } from '../resources/words'
import { AmountInput, asFailure, Choice, FormField, Input, SearchChoice, StateView, Toggle } from '../ui'
import { CHANNELS, engineOf } from './words'

export interface Typed {
  name: string
  channel: SourceChannel
  profileId?: string | undefined
  engineId?: string | undefined
  elementId?: string | undefined
  v2cAddress?: string | undefined
  v2cCommunity?: string | undefined
  syslog?: { host?: string | undefined; address?: string | undefined; zone?: string | undefined } | undefined
  expectedIntervalSeconds?: number | undefined
  enabled: boolean
  version?: number
}

const FOUND = 20
const USUAL_ZONE = 'UTC'
const ZONES = [...new Set([USUAL_ZONE, ...Intl.supportedValuesOf('timeZone')])]
const SECONDS = { least: 30, most: 86_400 }

function text(value: unknown) {
  return typeof value === 'string' ? value.trim() : ''
}

export function typedOf(source: EventSource): Typed {
  const { name, channel, enabled, version } = source
  return {
    name,
    channel,
    enabled,
    version,
    profileId: source.profileId ?? undefined,
    engineId: source.engineId ?? '',
    elementId: source.elementId ?? undefined,
    v2cAddress: source.v2cAddress ?? '',
    v2cCommunity: '',
    syslog: { host: source.syslog?.host ?? '', address: source.syslog?.address ?? '', zone: source.syslog?.zone ?? USUAL_ZONE },
    expectedIntervalSeconds: source.expectedIntervalSeconds ?? undefined,
  }
}

export function writtenOf(typed: Typed, pollProfileId: string | null = null): EventSourceChange {
  const { channel, syslog } = typed
  const isSnmp = channel !== 'SYSLOG_UDP'
  return {
    name: text(typed.name),
    channel,
    profileId: (isSnmp && typed.profileId) || null,
    pollProfileId,
    elementId: typed.elementId ?? null,
    engineId: (channel === 'SNMP_TRAP' && engineOf(text(typed.engineId))) || null,
    v2cAddress: (isSnmp && text(typed.v2cAddress)) || null,
    v2cCommunity: (isSnmp && text(typed.v2cAddress) && typed.v2cCommunity) || null,
    syslog: isSnmp ? null : { host: text(syslog?.host), address: text(syslog?.address), zone: syslog?.zone ?? USUAL_ZONE },
    enabled: typed.enabled,
    expectedIntervalSeconds: typed.expectedIntervalSeconds ?? null,
  }
}

function nameFault(value: unknown) {
  return /^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(text(value)) ? undefined : 'Write 1 to 64 letters, digits, - or _, and begin with a letter or digit.'
}

function engineFault(value: unknown, all: Partial<Typed>) {
  const engine = engineOf(text(value))
  if (engine === '') return all.profileId ? 'Write the engine ID that stands on the device.' : undefined
  return /^([0-9a-f]{2}){5,32}$/.test(engine) ? undefined : 'An engine ID has 10 to 64 hex digits, two for each byte.'
}

function profileFault(value: unknown, all: Partial<Typed>) {
  if (value) return undefined
  if (all.channel === 'SNMP_TRAP' && engineOf(text(all.engineId))) return 'A device with an engine ID needs a login.'
  return text(all.v2cAddress) ? undefined : 'Choose the login of the device.'
}

function hostFault(value: unknown) {
  return /^[A-Za-z0-9][A-Za-z0-9._:-]{0,252}$/.test(text(value)) ? undefined : 'Write 1 to 253 letters, digits, dots, colons, - or _, and begin with a letter or digit.'
}

function addressFault(value: unknown) {
  return text(value) ? undefined : 'Write the address that the lines come from.'
}

function intervalFault(value: unknown) {
  const isGood = value === undefined || value === null || (typeof value === 'number' && Number.isInteger(value) && value >= SECONDS.least && value <= SECONDS.most)
  return isGood ? undefined : 'Write 30 to 86,400 seconds, or leave it empty.'
}

interface PickProps {
  id?: string
  value?: string
  onChange?: (value: string | undefined) => void
}

function ElementPick({ value, onChange, ...rest }: PickProps) {
  const [search, setSearch] = useState('')
  const wanted = search.trim()
  const { data, isFetching } = useListResources<ResourcePage, Error>({ limit: FOUND, kind: 'MANAGED_ELEMENT', ...(wanted ? { name: wanted } : {}) })
  const chosen = useGetResource<Resource, Error>(value ?? '', undefined, { query: { enabled: Boolean(value) } })
  const found = [...(chosen.data && !data?.items.some(({ id }) => id === value) ? [chosen.data] : []), ...(data?.items ?? [])]
  return <SearchChoice {...rest} value={value ?? null} isLoading={isFetching} onSearch={setSearch} options={found.map(({ id, name }) => ({ value: id, label: name }))} onChange={onChange} />
}

function SyslogFields() {
  return (
    <>
      <FormField name={['syslog', 'host']} label="Host name in the lines" help="As the device writes it into each line. Capital letters make no difference." check={hostFault}>
        <Input autoCapitalize="none" spellCheck={false} />
      </FormField>
      <FormField
        name={['syslog', 'address']}
        label="Address of the device"
        help="Lines with this host name from another address are kept apart. Syslog over UDP is not signed and counts as low trust."
        check={addressFault}
      >
        <Input spellCheck={false} />
      </FormField>
      <FormField name={['syslog', 'zone']} label="Time zone of the device" help="For lines in the old format, which do not say in which zone their time is.">
        <Choice options={ZONES} />
      </FormField>
    </>
  )
}

function SnmpFields({ channel, source }: { channel: SourceChannel; source: EventSource | undefined }) {
  const { data, error, refetch } = useListSourceProfiles<SourceProfilePage, Error>({ limit: MOST })
  const listed = (data?.items ?? []).map(({ id, name }) => ({ value: id, label: name }))
  const standing = source?.profileId
  const logins = standing && !listed.some(({ value }) => value === standing) ? [{ value: standing, label: 'The login it has now' }, ...listed] : listed
  const isNamedLater = data?.nextCursor ? ` Only the first ${String(MOST)} are listed here.` : ''
  return (
    <>
      {error && !data ? <StateView kind="error" title="The logins cannot be loaded" failure={asFailure(error)} onRetry={refetch} /> : null}
      <FormField name="profileId" label="Login of the device" help={`A tenant administrator adds logins under Credentials.${isNamedLater}`} check={profileFault}>
        <Choice allowClear loading={!data && !error} options={logins} />
      </FormField>
      {channel === 'SNMP_TRAP' ? (
        <FormField name="engineId" label="Engine ID" help="In hex, as the device shows it. It belongs to one device only." check={engineFault}>
          <Input autoCapitalize="none" spellCheck={false} />
        </FormField>
      ) : null}
      <FormField name="v2cAddress" label="Address for version 2c" help="Only for old devices without version 3. Their messages are not signed and count as low trust.">
        <Input spellCheck={false} />
      </FormField>
      <FormField name="v2cCommunity" label="Community for version 2c" help={source?.v2cAddress ? 'Leave empty to keep the one that is stored.' : 'Needed when an address stands above.'}>
        <Input.Password autoComplete="new-password" />
      </FormField>
    </>
  )
}

export function SourceFields({ source }: { source?: EventSource }) {
  const [channel, setChannel] = useState<SourceChannel>(source?.channel ?? 'SNMP_TRAP')
  return (
    <>
      <FormField name="name" label="Name" help="Best the name that the device has in the network." check={nameFault}>
        <Input spellCheck={false} />
      </FormField>
      <FormField name="elementId" label="Network element" help="Its alarms are tied to this element.">
        <ElementPick />
      </FormField>
      <FormField name="channel" label="Kind of message" help="The device repeats an inform until Faultline has stored it. A trap is sent once.">
        <Choice
          options={choices(CHANNELS)}
          onChange={(chosen) => {
            setChannel(chosen as SourceChannel)
          }}
        />
      </FormField>
      {channel === 'SYSLOG_UDP' ? <SyslogFields /> : <SnmpFields channel={channel} source={source} />}
      <FormField name="expectedIntervalSeconds" label="Longest silence" help="How often at least something should come. Leave empty when nobody knows." check={intervalFault}>
        <AmountInput unit="s" />
      </FormField>
      <FormField name="enabled" label="Accept its events">
        <Toggle />
      </FormField>
    </>
  )
}
