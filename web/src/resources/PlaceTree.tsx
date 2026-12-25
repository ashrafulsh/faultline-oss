import { getListChildrenQueryKey, getListResourcesQueryKey, listChildren, listResources, type Resource } from '../../target/generated/inventory'
import { asFailure, Button, StateView, Tree, TreeItem } from '../ui'
import { useMore } from './network'
import { kindOf, mayHold, MOST } from './words'

interface TreeProps {
  chosen: string | null
  onChoose: (id: string | undefined) => void
}

type Loaded = ReturnType<typeof useMore<Resource>>

function Places({ places, chosen, onChoose }: TreeProps & { places: Loaded }) {
  const { items, error, refetch, hasNextPage, isFetchingNextPage, fetchNextPage } = places
  if (error && !items) return <StateView kind="error" title="This place cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!items) return <StateView kind="loading" label="Loading what is in it" />
  return (
    <Tree>
      {items.map((place) => (
        <TreeItem
          key={place.id}
          name={place.name}
          about={kindOf(place)}
          chosen={chosen === place.id}
          onChoose={() => {
            onChoose(place.id)
          }}
          {...(mayHold(place) ? { below: () => <Below id={place.id} chosen={chosen} onChoose={onChoose} /> } : {})}
        />
      ))}
      {hasNextPage ? (
        <li>
          <Button type="link" size="small" loading={isFetchingNextPage} onClick={() => void fetchNextPage()}>
            Show more
          </Button>
        </li>
      ) : null}
    </Tree>
  )
}

function Below({ id, ...rest }: TreeProps & { id: string }) {
  const places = useMore(getListChildrenQueryKey(id), (cursor, signal) => listChildren(id, { limit: MOST, ...(cursor ? { cursor } : {}) }, { signal }))
  return <Places places={places} {...rest} />
}

export function PlaceTree(props: TreeProps) {
  const wish = { kind: 'REGION', limit: MOST } as const
  const regions = useMore(getListResourcesQueryKey(wish), (cursor, signal) => listResources({ ...wish, ...(cursor ? { cursor } : {}) }, { signal }))
  return (
    <>
      <Tree>
        <TreeItem
          name="Whole network"
          chosen={props.chosen === null}
          onChoose={() => {
            props.onChoose(undefined)
          }}
        />
      </Tree>
      <Places places={regions} {...props} />
    </>
  )
}
