import { useMutation, useQueryClient } from '@tanstack/react-query'
import { changeTenantStatus, getListTenantsQueryKey, useListTenants, type Tenant, type TenantPage } from '../../target/generated/inventory'
import { asFailure, Button, ConfirmAction, DataTable, Facts, PageHeader, StateView, StatusTag, useAddress, When, type Column, type StateMap } from '../ui'
import { FirstAdministrator } from './FirstAdministrator'
import { NewTenant } from './NewTenant'

const ROWS = 50

const STATES: StateMap = {
  ACTIVE: { word: 'Working', tone: 'good' },
  SUSPENDED: { word: 'Suspended', tone: 'warn' },
}

const COLUMNS: Column<Tenant>[] = [
  { name: 'name', title: 'Operator', type: 'text', value: (tenant) => tenant.name },
  { name: 'slug', title: 'Short name', type: 'text', width: 220, value: (tenant) => tenant.slug },
  { name: 'status', title: 'Status', type: 'state', states: STATES, value: (tenant) => tenant.status },
  { name: 'zone', title: 'Time zone', type: 'text', width: 220, value: (tenant) => tenant.zone },
  { name: 'created', title: 'Added', type: 'time', width: 210, value: (tenant) => tenant.createdAt },
]

const CHANGES = {
  ACTIVE: { to: 'SUSPENDED', action: 'Suspend operator', effect: 'Its people and programs are refused within seconds. What is stored stays stored.' },
  SUSPENDED: { to: 'ACTIVE', action: 'Let operator work again', effect: 'Its people and programs can sign in and work again within seconds.' },
} as const

function TenantDetail({ tenant }: { tenant: Tenant }) {
  const client = useQueryClient()
  const change = useMutation({
    mutationFn: (status: Tenant['status']) => changeTenantStatus(tenant.id, { status }, { headers: { 'If-Match': `"${String(tenant.version)}"` } }),
    onSettled: () => client.invalidateQueries({ queryKey: getListTenantsQueryKey() }),
  })
  const { to, action, effect } = CHANGES[tenant.status]
  return (
    <>
      <Facts
        facts={{
          Status: <StatusTag state={tenant.status} states={STATES} />,
          'Short name': tenant.slug,
          'Time zone': tenant.zone,
          Added: <When at={tenant.createdAt} />,
        }}
      />
      <FirstAdministrator slug={tenant.slug} />
      {change.error ? <StateView kind="error" title="The status was not changed" failure={asFailure(change.error)} /> : null}
      <ConfirmAction key={tenant.status} action={action} object={tenant.name} effect={effect} harmless={to === 'ACTIVE'} onConfirm={() => change.mutateAsync(to)} />
    </>
  )
}

function TenantList() {
  const { read, change } = useAddress()
  const cursor = read('cursor')
  const { data, ...answer } = useListTenants<TenantPage, Error>({ limit: ROWS, ...(cursor ? { cursor } : {}) })
  const add = (
    <Button
      type="primary"
      onClick={() => {
        change({ new: 'yes', open: undefined })
      }}
    >
      Add operator
    </Button>
  )
  return (
    <>
      <PageHeader title="Operators" action={add} />
      <DataTable
        name="tenants"
        label="Operators"
        answer={{ data: data?.items, ...answer }}
        columns={COLUMNS}
        rowId={(tenant) => tenant.id}
        next={data?.nextCursor ?? undefined}
        detail={{ title: (tenant) => tenant.name, body: (tenant) => <TenantDetail tenant={tenant} /> }}
        empty={{ title: 'No operators yet', next: <p>Add the first one with the button above.</p> }}
      />
    </>
  )
}

export function TenantsPage() {
  return useAddress().read('new') ? <NewTenant /> : <TenantList />
}
