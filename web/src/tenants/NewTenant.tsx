import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { createTenant, getListTenantsQueryKey, useListZones, type NewTenant as Wanted, type Tenant, type Zones } from '../../target/generated/inventory'
import { asFailure, Button, Choice, FormField, FormPage, Input, PageHeader, StateView, useAddress } from '../ui'
import { FirstAdministrator } from './FirstAdministrator'

function nameFault(value: unknown) {
  const length = typeof value === 'string' ? Array.from(value.trim()).length : 0
  return length < 2 || length > 80 ? 'Write a name with 2 to 80 characters.' : undefined
}

function slugFault(value: unknown) {
  return typeof value === 'string' && /^[a-z][a-z0-9-]{2,30}$/.test(value) ? undefined : 'Begin with a small letter and write 3 to 31 small letters, digits or hyphens.'
}

function zoneFault(value: unknown) {
  return value ? undefined : 'Choose the time zone.'
}

function useCreate() {
  const client = useQueryClient()
  const sent = useRef({ body: '', key: '' })
  return useMutation({
    mutationFn: (wanted: Wanted) => {
      const body = JSON.stringify(wanted)
      if (sent.current.body !== body) sent.current = { body, key: crypto.randomUUID() }
      return createTenant(wanted, { headers: { 'Idempotency-Key': sent.current.key } })
    },
    onSuccess: () => client.invalidateQueries({ queryKey: getListTenantsQueryKey() }),
  })
}

function Fields({ onMade }: { onMade: (tenant: Tenant) => void }) {
  const { data, error, refetch } = useListZones<Zones, Error>({ query: { staleTime: Infinity } })
  const create = useCreate()
  if (error && !data) return <StateView kind="error" title="The list of time zones cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the form" />
  return (
    <FormPage<Wanted> submit="Add operator" saved="Operator added." onSave={async (wanted) => { onMade(await create.mutateAsync(wanted)) }}>
      <FormField name="name" label="Name" check={nameFault}>
        <Input />
      </FormField>
      <FormField name="slug" label="Short name" help="Stands in commands and cannot be changed later." check={slugFault}>
        <Input autoCapitalize="none" spellCheck={false} />
      </FormField>
      <FormField name="zone" label="Time zone" help="Times are shown in this zone, and its working days are counted in it." check={zoneFault}>
        <Choice options={data.items} />
      </FormField>
    </FormPage>
  )
}

export function NewTenant() {
  const { change } = useAddress()
  const [made, setMade] = useState<Tenant>()
  const back = (
    <Button
      onClick={() => {
        change({ new: undefined })
      }}
    >
      Show all operators
    </Button>
  )
  return (
    <>
      <PageHeader title={made ? `${made.name} is added` : 'Add operator'} action={back} />
      <section aria-label="Operator">{made ? <FirstAdministrator slug={made.slug} /> : <Fields onMade={setMade} />}</section>
    </>
  )
}
