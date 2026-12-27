import { useMutation, useQuery } from '@tanstack/react-query'
import { getFindEngineOwnerQueryKey, getFindEngineOwnerUrl, removeEngineOwner, type EngineOwner } from '../../target/generated/intake'
import { useListTenants, type TenantPage } from '../../target/generated/inventory'
import { RequestFailed, requestVersion, type Version } from '../api/request'
import { useChanged } from '../resources/network'
import { MOST } from '../resources/words'
import { INTAKE } from '../sources/words'
import { asFailure, ConfirmAction, Facts, IdText, StateView, When } from '../ui'

const NOT_FOUND = 404
const LONGEST_REASON = 300

export function isEngine(text: string) {
  return /^([0-9a-f]{2}){5,32}$/i.test(text)
}

export function EngineHolder({ engine }: { engine: string }) {
  const changed = useChanged(INTAKE)
  const wanted = { engineId: engine.toLowerCase() }
  const { data, error, refetch } = useQuery<Version<EngineOwner>, Error>({
    queryKey: [...getFindEngineOwnerQueryKey(wanted), 'version'],
    queryFn: ({ signal }) => requestVersion<EngineOwner>(getFindEngineOwnerUrl(wanted), { signal }),
  })
  const tenants = useListTenants<TenantPage, Error>({ limit: MOST })
  const release = useMutation({
    mutationFn: ({ reason, tag }: { reason: string; tag: string }) => removeEngineOwner(wanted.engineId, { reason }, { headers: { 'If-Match': tag } }),
    onSettled: changed,
  })
  if (error instanceof RequestFailed && error.status === NOT_FOUND) {
    return (
      <StateView kind="empty" title="No operator holds this engine ID">
        <p>An operator can register it under Event sources. Messages from before are not taken in later.</p>
      </StateView>
    )
  }
  if (error && !data) return <StateView kind="error" title="The holder cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the holder" />
  const { tenantId, sourceId, createdAt, firstAuthenticatedAt } = data.content
  const name = tenants.data?.items.find(({ id }) => id === tenantId)?.name
  return (
    <section aria-label="Holder of the engine ID" className="fl-need">
      <h3>{name ?? 'An operator'} holds this engine ID</h3>
      <Facts
        facts={{
          'Engine ID': <IdText id={wanted.engineId} whole />,
          Operator: name ?? <IdText id={tenantId} />,
          'Event source': <IdText id={sourceId} />,
          'Held since': <When at={createdAt} />,
          'First signed message': firstAuthenticatedAt ? <When at={firstAuthenticatedAt} /> : 'None yet, so nobody has proved to own the device',
        }}
      />
      <ConfirmAction
        action="Take the engine ID away"
        object={name ?? tenantId}
        effect="Its event source loses the engine ID, and the traps of this device are no longer accepted until somebody registers it again. The operator reads your reason in its audit."
        askReason
        longestReason={LONGEST_REASON}
        onConfirm={(reason) => release.mutateAsync({ reason, tag: data.tag })}
      />
    </section>
  )
}
