import { useMutation } from '@tanstack/react-query'
import {
  createCredentialProfile,
  getCredentialProfile,
  removeCredentialProfile,
  replaceCredentialProfile,
  useGetCredentialProfile,
  useListCredentialProfiles,
  type CredentialProfile,
  type CredentialProfileChange,
  type CredentialProfilePage,
  type NewCredentialProfile,
} from '../../target/generated/intake'
import { useChanged, useSendOnce } from '../resources/network'
import { ROWS } from '../resources/words'
import { INTAKE, matching } from '../sources/words'
import { Button, ConfirmAction, DataTable, Facts, FormField, FormPage, Input, PageHeader, StatusTag, Tabs, useAddress, When, type Column, type StateMap } from '../ui'
import { ENCRYPTION, LoginFields, nameFault, SIGNING } from './fields'
import { Rotation } from './Rotation'

const STATES = {
  unused: { word: 'Not in use', tone: 'quiet' },
  used: { word: 'In use', tone: 'good' },
  changing: { word: 'Changing', tone: 'waiting' },
} satisfies StateMap

function stateOf({ rotation, inUse }: CredentialProfile): keyof typeof STATES {
  if (rotation) return 'changing'
  return inUse ? 'used' : 'unused'
}

const COLUMNS: Column<CredentialProfile>[] = [
  { name: 'name', title: 'Name', type: 'text', value: ({ name }) => name },
  { name: 'user', title: 'User name', type: 'text', width: 240, value: ({ userName }) => userName },
  { name: 'state', title: 'State', type: 'state', states: STATES, value: stateOf },
  { name: 'signing', title: 'Signing', type: 'text', width: 110, value: ({ authProtocol }) => SIGNING[authProtocol] },
  { name: 'encryption', title: 'Encryption', type: 'text', width: 110, value: ({ privacyProtocol }) => ENCRYPTION[privacyProtocol] },
  { name: 'changed', title: 'Changed', type: 'time', width: 210, value: ({ updatedAt }) => updatedAt },
]

type Typed = CredentialProfileChange & { version?: number }

function loginOf({ name, userName, authProtocol, privacyProtocol, keyExtension }: CredentialProfile): CredentialProfileChange {
  return { name, userName, authProtocol, privacyProtocol, keyExtension }
}

function typedOf(profile: CredentialProfile): Typed {
  return { ...loginOf(profile), version: profile.version }
}

function Change({ profile }: { profile: CredentialProfile }) {
  const { id, inUse, rotation } = profile
  const changed = useChanged(INTAKE)
  const isFixed = inUse || rotation !== null
  const save = useMutation({
    mutationFn: ({ version = profile.version, authPassphrase, privacyPassphrase, ...typed }: Typed) =>
      replaceCredentialProfile(id, { ...loginOf(profile), ...typed, ...(authPassphrase && privacyPassphrase ? { authPassphrase, privacyPassphrase } : {}) }, matching(version)),
    onSuccess: changed,
    gcTime: 0,
  })
  return (
    <FormPage<Typed>
      submit="Save login"
      saved="Login saved."
      initial={typedOf(profile)}
      onSave={(typed) => save.mutateAsync(typed)}
      onLoadNewer={async () => {
        const newer = await getCredentialProfile(id)
        await changed()
        return typedOf(newer)
      }}
    >
      <FormField name="version" label="Version" hidden>
        <Input />
      </FormField>
      <FormField name="name" label="Name" check={nameFault}>
        <Input />
      </FormField>
      {isFixed ? null : <LoginFields isKept />}
    </FormPage>
  )
}

function Details({ profile }: { profile: CredentialProfile }) {
  const { id, name, version, inUse, userName, authProtocol, privacyProtocol, updatedAt } = profile
  const { change: go } = useAddress()
  const changed = useChanged(INTAKE)
  const remove = useMutation({
    mutationFn: () => removeCredentialProfile(id, matching(version)),
    onSuccess: () => {
      go({ open: undefined, tab: undefined }, { keepPlace: true, replace: true })
    },
    onSettled: changed,
  })
  return (
    <>
      <Facts
        facts={{
          State: <StatusTag state={stateOf(profile)} states={STATES} />,
          'User name': userName,
          Signing: SIGNING[authProtocol],
          Encryption: ENCRYPTION[privacyProtocol],
          Passphrases: 'Stored encrypted. Nobody can read them here.',
          Changed: <When at={updatedAt} />,
        }}
      />
      {inUse ? (
        <p>Event sources use this login. Its user and passphrases change step by step under New passphrases, so that no device is locked out.</p>
      ) : (
        <ConfirmAction action="Remove login" object={name} effect="Its passphrases are deleted and cannot come back." onConfirm={() => remove.mutateAsync()} />
      )}
    </>
  )
}

function Detail({ profile }: { profile: CredentialProfile }) {
  const { read, change } = useAddress()
  return (
    <Tabs
      activeKey={read('tab') ?? 'details'}
      onChange={(tab) => {
        change({ tab: tab === 'details' ? undefined : tab }, { keepPlace: true, replace: true })
      }}
      items={[
        { key: 'details', label: 'Details', children: <Details profile={profile} /> },
        { key: 'change', label: 'Change', children: <Change profile={profile} /> },
        ...(profile.inUse || profile.rotation ? [{ key: 'rotation', label: 'New passphrases', children: <Rotation profile={profile} /> }] : []),
      ]}
    />
  )
}

function useApart() {
  const id = useAddress().read('open') ?? ''
  const { data, error, isPending } = useGetCredentialProfile<CredentialProfile, Error>(id, { query: { enabled: id !== '' } })
  return { row: data, error, isPending }
}

function List() {
  const cursor = useAddress().read('cursor')
  const { data, ...answer } = useListCredentialProfiles<CredentialProfilePage, Error>({ limit: ROWS, ...(cursor ? { cursor } : {}) })
  return (
    <DataTable
      name="credentials"
      label="Credentials"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS}
      rowId={({ id }) => id}
      next={data?.nextCursor ?? undefined}
      detail={{ title: ({ name }) => name, body: (profile) => <Detail profile={profile} />, apart: useApart() }}
      empty={{ title: 'No logins yet', next: <p>Add the user and passphrases that your devices sign with.</p> }}
    />
  )
}

function NewLogin() {
  const { change } = useAddress()
  const changed = useChanged(INTAKE)
  const create = useSendOnce((wanted: NewCredentialProfile, headers) => createCredentialProfile(wanted, { headers }), JSON.stringify)
  return (
    <>
      <PageHeader
        title="Add login"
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
        <p className="fl-muted fl-under-title">An SNMPv3 user that one or more devices share. The passphrases go in once and never come out.</p>
      </PageHeader>
      <section aria-label="Login">
        <FormPage<NewCredentialProfile>
          submit="Add login"
          saved="Login added."
          initial={{ authProtocol: 'SHA_256', privacyProtocol: 'AES_128', keyExtension: 'STANDARD' }}
          onSave={async (wanted) => {
            const made = await create.mutateAsync(wanted)
            await changed()
            change({ new: undefined, open: made.id })
          }}
        >
          <FormField name="name" label="Name" help="For people, such as Core routers." check={nameFault}>
            <Input />
          </FormField>
          <LoginFields />
        </FormPage>
      </section>
    </>
  )
}

export function CredentialsPage() {
  const { read, change } = useAddress()
  if (read('new')) return <NewLogin />
  return (
    <>
      <PageHeader
        title="Credentials"
        action={
          <Button
            type="primary"
            onClick={() => {
              change({ new: 'yes', open: undefined })
            }}
          >
            Add login
          </Button>
        }
      />
      <List />
    </>
  )
}
