import { getListRelationsQueryKey, listRelations, type RelationType, type RelationView, type Resource } from '../../target/generated/inventory'
import { asFailure, Button, StateView, useAddress } from '../ui'
import { useMore } from './network'
import { KINDS, ROWS } from './words'

const WORDS: Record<RelationType, { from: string; to: string }> = {
  CONNECTS: { from: 'Joined to', to: 'Joined to' },
  DEPENDS_ON: { from: 'Depends on', to: 'Is needed by' },
  CARRIED_BY: { from: 'Is carried by', to: 'Carries' },
  POWERED_BY: { from: 'Gets power from', to: 'Gives power to' },
}

function Line({ view: { relation, other }, isFrom }: { view: RelationView; isFrom: boolean }) {
  const { change } = useAddress()
  return (
    <li>
      {WORDS[relation.type][isFrom ? 'from' : 'to']}{' '}
      <Button
        type="link"
        size="small"
        title={other.dn}
        onClick={() => {
          change({ open: other.id }, { keepPlace: true })
        }}
      >
        {other.name}
      </Button>{' '}
      <span className="fl-muted">{KINDS[other.kind]}</span>
    </li>
  )
}

export function Relations({ resource: { id } }: { resource: Resource }) {
  const { items, error, refetch, hasNextPage, isFetchingNextPage, fetchNextPage } = useMore(getListRelationsQueryKey(id), (cursor, signal) =>
    listRelations(id, { limit: ROWS, ...(cursor ? { cursor } : {}) }, { signal }),
  )
  if (error && !items) return <StateView kind="error" title="The relations cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!items) return <StateView kind="loading" label="Loading the relations" />
  if (items.length === 0) {
    return (
      <StateView kind="empty" title="It is joined to nothing">
        <p>Power units come with an import, in the column powered_by.</p>
      </StateView>
    )
  }
  return (
    <>
      <ul className="fl-lines" aria-label="Relations">
        {items.map((view) => (
          <Line key={view.relation.id} view={view} isFrom={view.relation.fromId === id} />
        ))}
      </ul>
      {hasNextPage ? (
        <Button loading={isFetchingNextPage} onClick={() => void fetchNextPage()}>
          Show more relations
        </Button>
      ) : null}
    </>
  )
}
