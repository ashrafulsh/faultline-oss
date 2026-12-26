import type { Resource } from '../../target/generated/inventory'
import { Button, Facts, StateView, Tabs, useAddress, When } from '../ui'
import { Needs } from '../services/Needs'
import { History } from './History'
import { Planned } from './Planned'
import { Relations } from './Relations'
import { isPlace, mayHold } from './words'

function shown(value: unknown) {
  return typeof value === 'string' ? value : JSON.stringify(value)
}

function Observed({ resource: { observed, observedAt } }: { resource: Resource }) {
  if (!observed) {
    return (
      <StateView kind="empty" title="The network has not reported this part yet">
        <p>What people planned stands under Planned.</p>
      </StateView>
    )
  }
  return (
    <Facts
      facts={{ ...(observedAt ? { Reported: <When at={observedAt} /> } : {}), ...Object.fromEntries(Object.entries(observed).map(([name, value]) => [name, shown(value)])) }}
    />
  )
}

export function ResourceDetail({ resource }: { resource: Resource }) {
  const { read, change } = useAddress()
  return (
    <>
      {mayHold(resource) && read('in') !== resource.id ? (
        <Button
          onClick={() => {
            change({ in: resource.id, open: undefined, kind: undefined, role: undefined, lifecycle: undefined, name: undefined })
          }}
        >
          Show what is in it
        </Button>
      ) : null}
      <Tabs
        activeKey={read('tab') ?? 'planned'}
        onChange={(tab) => {
          change({ tab: tab === 'planned' ? undefined : tab }, { keepPlace: true, replace: true })
        }}
        items={[
          { key: 'planned', label: 'Planned', children: <Planned resource={resource} /> },
          { key: 'observed', label: 'Observed', children: <Observed resource={resource} /> },
          ...(isPlace(resource) ? [] : [{ key: 'needs', label: 'Needs', children: <Needs of={{ type: 'RESOURCE', id: resource.id }} isOpen={resource.lifecycle !== 'removed'} /> }]),
          { key: 'relations', label: 'Relations', children: <Relations resource={resource} /> },
          { key: 'history', label: 'History', children: <History resource={resource} /> },
        ]}
      />
    </>
  )
}
