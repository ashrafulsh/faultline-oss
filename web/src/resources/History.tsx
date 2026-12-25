import { getListResourceHistoryQueryKey, listResourceHistory, useGetResource, type Resource, type ResourceState } from '../../target/generated/inventory'
import { asFailure, Button, Difference, FilterBar, startOfDay, StateView, useAddress, useSettings, When, type Filter } from '../ui'
import { useMore } from './network'
import { ResourceFacts } from './Planned'
import { LIFECYCLES, ROWS } from './words'

const PREFIX = 'history'
const DAY: Filter[] = [{ type: 'day', name: 'day', label: 'State at the end of' }]

function shown({ name, dn, lifecycle, vendor, model, serial, management, planned }: Resource): Record<string, string | null> {
  return {
    Name: name,
    'Whole name': dn,
    State: LIFECYCLES[lifecycle]?.word ?? lifecycle,
    Vendor: vendor,
    Model: model,
    'Serial number': serial,
    'Management address': management ? `${management.address}, port ${String(management.port)}` : null,
    ...Object.fromEntries(Object.entries(planned).map(([key, value]) => [key, String(value)])),
  }
}

function changedOnly(before: Record<string, string | null>, after: Record<string, string | null>) {
  const names = [...new Set([...Object.keys(before), ...Object.keys(after)])].filter((name) => (before[name] ?? null) !== (after[name] ?? null))
  return { before: Object.fromEntries(names.map((name) => [name, before[name] ?? null])), after: Object.fromEntries(names.map((name) => [name, after[name] ?? null])) }
}

function Then({ id, at }: { id: string; at: string }) {
  const { data, error, refetch } = useGetResource<Resource, Error & { status?: number }>(id, { asOf: at })
  if (error?.status === 404) return <StateView kind="empty" title="It was not planned yet on this day" />
  if (error) return <StateView kind="error" title="The past state cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the past state" />
  return <ResourceFacts resource={data} isWhole />
}

function Entry({ state, older }: { state: ResourceState; older: ResourceState | undefined }) {
  const difference = older ? changedOnly(shown(older.resource), shown(state.resource)) : undefined
  return (
    <li>
      <When at={state.validFrom} /> {older ? 'changed' : state.resource.version === 1 ? 'added' : 'stood as it is now shown'} by {state.actorName ?? 'the system'}
      {difference ? <Difference {...difference} /> : null}
    </li>
  )
}

export function History({ resource }: { resource: Resource }) {
  const { zone } = useSettings()
  const day = useAddress(PREFIX).read('day')
  const at = startOfDay(day ?? '', zone, 1)
  const { items, error, refetch, hasNextPage, isFetchingNextPage, fetchNextPage } = useMore(getListResourceHistoryQueryKey(resource.id), (cursor, signal) =>
    listResourceHistory(resource.id, { limit: ROWS, ...(cursor ? { cursor } : {}) }, { signal }),
  )
  if (error && !items) return <StateView kind="error" title="The history cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  return (
    <>
      <FilterBar filters={DAY} prefix={PREFIX} />
      <div className="fl-past">
        {at ? <Then id={resource.id} at={at} /> : null}
        {items ? (
          <ol className="fl-lines" aria-label="Changes, newest first">
            {items.map((state, place) => (
              <Entry key={state.validFrom} state={state} older={items[place + 1]} />
            ))}
          </ol>
        ) : (
          <StateView kind="loading" label="Loading the history" />
        )}
        {hasNextPage ? (
          <Button loading={isFetchingNextPage} onClick={() => void fetchNextPage()}>
            Show older changes
          </Button>
        ) : null}
      </div>
    </>
  )
}
