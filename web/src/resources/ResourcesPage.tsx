import { useGetResource, useListChildren, useListResources, type ListResourcesParams, type Resource, type ResourcePage } from '../../target/generated/inventory'
import { useSession } from '../session/session'
import { asFailure, Button, DataTable, PageHeader, SplitPage, StateView, useAddress, type Column, type Filter } from '../ui'
import { NewResource } from './NewResource'
import { PlaceTree } from './PlaceTree'
import { ResourceDetail } from './ResourceDetail'
import { choices, holderOf, kindOf, KINDS, kindsIn, LIFECYCLES, ROLES, ROWS } from './words'

const COLUMNS: Column<Resource>[] = [
  { name: 'name', title: 'Name', type: 'text', value: (resource) => resource.name },
  { name: 'kind', title: 'Kind', type: 'text', width: 170, value: kindOf },
  { name: 'lifecycle', title: 'State', type: 'state', states: LIFECYCLES, value: (resource) => resource.lifecycle },
  { name: 'vendor', title: 'Vendor', type: 'text', width: 120, value: (resource) => resource.vendor },
  { name: 'model', title: 'Model', type: 'text', width: 140, value: (resource) => resource.model },
  { name: 'serial', title: 'Serial number', type: 'text', width: 150, optional: true, value: (resource) => resource.serial },
  { name: 'address', title: 'Address', type: 'text', width: 140, optional: true, value: (resource) => resource.management?.address },
]

const HOLDER: Column<Resource> = { name: 'holder', title: 'Stands in', type: 'text', width: 230, value: holderOf }
const COLUMNS_OF_ALL = [...COLUMNS.slice(0, 2), HOLDER, ...COLUMNS.slice(2)]

const FILTER_NAMES = ['name', 'kind', 'role', 'lifecycle'] as const
const FILTERS: Filter[] = [
  { type: 'search', name: 'name', label: 'Name begins with' },
  { type: 'choice', name: 'kind', label: 'Kind', options: choices(KINDS) },
  { type: 'choice', name: 'role', label: 'Role', options: choices(ROLES) },
  { type: 'choice', name: 'lifecycle', label: 'State', options: Object.entries(LIFECYCLES).map(([value, { word }]) => ({ value, label: word })) },
]

function useApart() {
  const id = useAddress().read('open') ?? ''
  const { data, error, isPending } = useGetResource<Resource, Error>(id, undefined, { query: { enabled: id !== '' } })
  return { row: data, error, isPending }
}

function useWish() {
  const { read } = useAddress()
  const cursor = read('cursor')
  return { limit: ROWS, ...(cursor ? { cursor } : {}) }
}

function useDetail() {
  return { title: (resource: Resource) => resource.name, body: (resource: Resource) => <ResourceDetail resource={resource} />, apart: useApart() }
}

function Everything() {
  const { read } = useAddress()
  const filters = Object.fromEntries(FILTER_NAMES.map((name) => [name, read(name)]).filter(([, value]) => value))
  const { data, ...answer } = useListResources<ResourcePage, Error>({ ...useWish(), ...filters } as ListResourcesParams)
  return (
    <DataTable
      name="resources"
      label="Resources"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS_OF_ALL}
      filters={FILTERS}
      rowId={(resource) => resource.id}
      next={data?.nextCursor ?? undefined}
      detail={useDetail()}
      empty={{ title: 'No resources yet', next: <p>Import a file or load the demo network.</p> }}
    />
  )
}

function Inside({ place }: { place: Resource }) {
  const { change } = useAddress()
  const { data, ...answer } = useListChildren<ResourcePage, Error>(place.id, useWish())
  return (
    <>
      <div className="fl-place">
        <h2 dir="auto">{place.name}</h2>
        <span className="fl-muted">{[kindOf(place), holderOf(place)].filter(Boolean).join(' in ')}</span>
        <Button
          type="link"
          onClick={() => {
            change({ open: place.id }, { keepPlace: true, replace: true })
          }}
        >
          Show its details
        </Button>
      </div>
      <DataTable
        name="resources"
        label="Resources"
        answer={{ data: data?.items, ...answer }}
        columns={COLUMNS}
        rowId={(resource) => resource.id}
        next={data?.nextCursor ?? undefined}
        detail={useDetail()}
        empty={{ title: `Nothing stands in ${place.name} yet` }}
      />
    </>
  )
}

export function ResourcesPage() {
  const { permissions } = useSession()
  const { read, change } = useAddress()
  const chosen = read('in')
  const { data: place, error, refetch } = useGetResource<Resource, Error>(chosen ?? '', undefined, { query: { enabled: chosen !== null } })
  const mayAdd = permissions.includes('inventory:write') && (chosen === null || (place !== undefined && place.lifecycle !== 'removed' && kindsIn(place).length > 0))
  if (mayAdd && read('new')) return <NewResource place={chosen === null ? undefined : place} />
  const add = mayAdd ? (
    <Button
      type="primary"
      onClick={() => {
        change({ new: 'yes', open: undefined })
      }}
    >
      Add resource
    </Button>
  ) : null
  const tree = (
    <PlaceTree
      chosen={chosen}
      onChoose={(id) => {
        change({ in: id, open: undefined, ...Object.fromEntries(FILTER_NAMES.map((name) => [name, undefined])) })
      }}
    />
  )
  return (
    <>
      <PageHeader title="Resources" action={add} />
      <SplitPage label="Places" side={tree}>
        {chosen === null ? (
          <Everything />
        ) : place ? (
          <Inside key={place.id} place={place} />
        ) : error ? (
          <StateView kind="error" title="This place cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
        ) : (
          <StateView kind="loading" shape="rows" label="Loading resources" />
        )}
      </SplitPage>
    </>
  )
}
