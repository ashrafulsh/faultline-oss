import { createService, useGetService, useListServices, type ListServicesParams, type NewService as Wanted, type Service, type ServicePage } from '../../target/generated/inventory'
import { useChanged, useSendOnce } from '../resources/network'
import { choices, ROWS } from '../resources/words'
import { useSession } from '../session/session'
import { Button, DataTable, FormPage, PageHeader, useAddress, type Column, type Filter } from '../ui'
import { ServiceDetail } from './ServiceDetail'
import { ServiceFields, writtenOf, type Typed } from './ServiceFields'
import { CRITICALITIES, SERVICE_KINDS, SERVICE_STATES } from './words'

const COLUMNS: Column<Service>[] = [
  { name: 'name', title: 'Name', type: 'text', width: 300, value: ({ name }) => name },
  { name: 'code', title: 'Code', type: 'text', width: 170, value: ({ code }) => code },
  { name: 'criticality', title: 'Criticality', type: 'text', width: 120, value: ({ criticality }) => CRITICALITIES[criticality] },
  { name: 'state', title: 'State', type: 'state', states: SERVICE_STATES, value: ({ state }) => state },
  { name: 'customer', title: 'Customer', type: 'text', width: 220, value: ({ customerRef }) => customerRef },
  { name: 'kind', title: 'Kind', type: 'text', width: 160, value: ({ kind }) => SERVICE_KINDS[kind] },
]

const FILTER_NAMES = ['search', 'criticality', 'state', 'kind'] as const
const FILTERS: Filter[] = [
  { type: 'search', name: 'search', label: 'Name or code begins with' },
  { type: 'choice', name: 'criticality', label: 'Criticality', options: choices(CRITICALITIES) },
  { type: 'choice', name: 'state', label: 'State', options: Object.entries(SERVICE_STATES).map(([value, { word }]) => ({ value, label: word })) },
  { type: 'choice', name: 'kind', label: 'Kind', options: choices(SERVICE_KINDS) },
]

function useApart() {
  const id = useAddress().read('open') ?? ''
  const { data, error, isPending } = useGetService<Service, Error>(id, { query: { enabled: id !== '' } })
  return { row: data, error, isPending }
}

function List() {
  const { read } = useAddress()
  const cursor = read('cursor')
  const filters = Object.fromEntries(FILTER_NAMES.map((name) => [name, read(name)]).filter(([, value]) => value))
  const { data, ...answer } = useListServices<ServicePage, Error>({ limit: ROWS, ...(cursor ? { cursor } : {}), ...filters } as ListServicesParams)
  return (
    <DataTable
      name="services"
      label="Services"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS}
      filters={FILTERS}
      rowId={({ id }) => id}
      next={data?.nextCursor ?? undefined}
      detail={{ title: ({ name }) => name, body: (service) => <ServiceDetail service={service} />, apart: useApart() }}
      empty={{ title: 'No services yet', next: <p>Add the first one, or load the demo network.</p> }}
    />
  )
}

function NewService() {
  const { change } = useAddress()
  const changed = useChanged()
  const create = useSendOnce((wanted: Wanted, headers) => createService(wanted, { headers }), JSON.stringify)
  return (
    <>
      <PageHeader
        title="Add service"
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
        <p className="fl-muted fl-under-title">It begins as designed. Then write down what it needs and start it.</p>
      </PageHeader>
      <section aria-label="Service">
        <FormPage<Typed>
          submit="Add service"
          saved="Service added."
          initial={{ kind: 'CUSTOMER', criticality: 'normal' }}
          onSave={async (typed) => {
            const made = await create.mutateAsync(writtenOf(typed))
            await changed()
            change({ new: undefined, open: made.id, tab: 'needs' })
          }}
        >
          <ServiceFields />
        </FormPage>
      </section>
    </>
  )
}

export function ServicesPage() {
  const { permissions } = useSession()
  const { read, change } = useAddress()
  const mayAdd = permissions.includes('inventory:write')
  if (mayAdd && read('new')) return <NewService />
  const add = mayAdd ? (
    <Button
      type="primary"
      onClick={() => {
        change({ new: 'yes', open: undefined })
      }}
    >
      Add service
    </Button>
  ) : null
  return (
    <>
      <PageHeader title="Services" action={add} />
      <List />
    </>
  )
}
