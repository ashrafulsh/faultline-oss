import { useMutation } from '@tanstack/react-query'
import {
  createTenantCa,
  removeTenantCa,
  useListTenantCas,
  verifyTenantCa,
  type AuthorityProof,
  type NewTenantCa,
  type TenantCa,
  type TenantCaList,
} from '../../target/generated/intake'
import { useChanged, useSendOnce } from '../resources/network'
import { Button, ConfirmAction, DataTable, Facts, FormField, FormPage, IdText, Input, PageHeader, StatusTag, useAddress, When, type Column, type StateMap } from '../ui'
import { INTAKE, matching } from './words'

const SOON = 14 * 24 * 60 * 60 * 1000

const STATES = {
  waiting: { word: 'Waits for its proof', tone: 'waiting' },
  late: { word: 'Code has ended', tone: 'danger' },
  ended: { word: 'Certificate has ended', tone: 'danger' },
  soon: { word: 'Ends soon', tone: 'warn' },
  proven: { word: 'Proven', tone: 'good' },
} satisfies StateMap

function stateOf({ state, challengeUntil, notAfter }: TenantCa): keyof typeof STATES {
  const now = Date.now()
  const left = Date.parse(notAfter) - now
  if (left <= 0) return 'ended'
  if (state === 'PENDING') return Date.parse(challengeUntil) < now ? 'late' : 'waiting'
  return left < SOON ? 'soon' : 'proven'
}

const COLUMNS: Column<TenantCa>[] = [
  { name: 'name', title: 'Name', type: 'text', value: ({ name }) => name },
  { name: 'state', title: 'State', type: 'state', width: 210, states: STATES, value: stateOf },
  { name: 'end', title: 'Certificate ends', type: 'time', width: 210, value: ({ notAfter }) => notAfter },
  { name: 'sources', title: 'Event sources', type: 'amount', value: ({ sources }) => sources },
]

function pemFault(value: unknown) {
  return typeof value === 'string' && value.includes('-----BEGIN CERTIFICATE-----') ? undefined : 'Paste the whole text from BEGIN CERTIFICATE to END CERTIFICATE.'
}

function nameFault(value: unknown) {
  return typeof value === 'string' && value.trim() ? undefined : 'Write a name.'
}

function CertificateField({ label, help }: { label: string; help: string }) {
  return (
    <FormField name="certificate" label={label} help={help} check={pemFault}>
      <Input.TextArea rows={6} maxLength={16_384} spellCheck={false} autoCapitalize="none" className="fl-figures" />
    </FormField>
  )
}

function Proof({ authority: { id, challenge, challengeUntil } }: { authority: TenantCa }) {
  const changed = useChanged(INTAKE)
  const prove = useSendOnce((wanted: AuthorityProof, headers) => verifyTenantCa(id, wanted, { headers }), JSON.stringify)
  return (
    <section aria-label="Proof" className="fl-need">
      <h3>Prove that it is yours</h3>
      <p>Sign a new certificate with this authority. Its common name has to be this code:</p>
      <p>
        <IdText id={challenge} whole />
      </p>
      <p>
        The code is good until <When at={challengeUntil} />. No device can connect before the proof.
      </p>
      <FormPage<AuthorityProof>
        submit="Send proof"
        saved="Authority proven."
        onSave={async (wanted) => {
          await prove.mutateAsync(wanted)
          await changed()
        }}
      >
        <CertificateField label="Signed certificate" help="As PEM text. Its private key stays with you." />
      </FormPage>
    </section>
  )
}

function lossOf(sources: number) {
  if (sources === 0) return 'No event source uses it. It can be added again.'
  const who = sources === 1 ? '1 event source uses it and its device is' : `${String(sources)} event sources use it and their devices are`
  return `${who} disconnected. Nothing is accepted from there until another authority is chosen.`
}

function Detail({ authority }: { authority: TenantCa }) {
  const { id, name, version, subject, fingerprint, notAfter, sources } = authority
  const { change: go } = useAddress()
  const changed = useChanged(INTAKE)
  const state = stateOf(authority)
  const remove = useMutation({
    mutationFn: () => removeTenantCa(id, matching(version)),
    onSuccess: () => {
      go({ open: undefined }, { keepPlace: true, replace: true })
    },
    onSettled: changed,
  })
  return (
    <>
      <Facts
        facts={{
          State: <StatusTag state={state} states={STATES} />,
          Subject: subject,
          'Certificate ends': <When at={notAfter} />,
          'Event sources': sources,
          'SHA-256 of the certificate': <IdText id={fingerprint} />,
        }}
      />
      {state === 'late' ? <p>The code was good for 24 hours. Remove the authority and add it again to get a new one.</p> : null}
      {state === 'waiting' ? <Proof authority={authority} /> : null}
      <ConfirmAction action="Remove authority" object={name} effect={lossOf(sources)} onConfirm={() => remove.mutateAsync()} />
    </>
  )
}

export function AuthorityList() {
  const { data, ...answer } = useListTenantCas<TenantCaList, Error>()
  return (
    <DataTable
      name="authorities"
      label="Certificate authorities"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS}
      rowId={({ id }) => id}
      detail={{ title: ({ name }) => name, body: (authority) => <Detail authority={authority} /> }}
      empty={{ title: 'No certificate authorities yet', next: <p>Devices that send syslog over TLS show a certificate. Add the authority that signs these certificates.</p> }}
    />
  )
}

export function NewAuthority() {
  const { change } = useAddress()
  const changed = useChanged(INTAKE)
  const create = useSendOnce((wanted: NewTenantCa, headers) => createTenantCa(wanted, { headers }), JSON.stringify)
  return (
    <>
      <PageHeader
        title="Add certificate authority"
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
        <p className="fl-muted fl-under-title">It signs the certificates of your devices. Afterwards you prove that it is yours.</p>
      </PageHeader>
      <section aria-label="Certificate authority">
        <FormPage<NewTenantCa>
          submit="Add authority"
          saved="Authority added."
          onSave={async ({ name, certificate }) => {
            const made = await create.mutateAsync({ name: name.trim(), certificate })
            await changed()
            change({ new: undefined, open: made.id })
          }}
        >
          <FormField name="name" label="Name" help="For people, such as Access network." check={nameFault}>
            <Input maxLength={80} />
          </FormField>
          <CertificateField label="Certificate of the authority" help="As PEM text. Never paste a private key here." />
        </FormPage>
      </section>
    </>
  )
}
