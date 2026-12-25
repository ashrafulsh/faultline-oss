import { useMutation } from '@tanstack/react-query'
import { changeResource, getResource, removeResource, type Resource, type ResourceChange } from '../../target/generated/inventory'
import { useSession } from '../session/session'
import { asFailure, Button, ConfirmAction, Facts, Flex, FormField, FormPage, IdText, Input, StateView, StatusTag, When } from '../ui'
import { useChanged } from './network'
import { PlannedFields } from './PlannedFields'
import { agentOf, typedOf, writtenOf, type Typed } from './values'
import { kindOf, LIFECYCLES } from './words'

type Step = NonNullable<ResourceChange['lifecycle']>

const STEPS: Record<Resource['lifecycle'], { to: Step; action: string } | undefined> = {
  planned: { to: 'installed', action: 'Mark as installed' },
  installed: { to: 'pendingRemoval', action: 'Plan its removal' },
  pendingRemoval: { to: 'installed', action: 'Keep it installed' },
  removed: undefined,
}

export function ResourceFacts({ resource, isWhole }: { resource: Resource; isWhole: boolean }) {
  const { management, planned } = resource
  const written = { Vendor: resource.vendor, Model: resource.model, 'Serial number': resource.serial, 'Management address': management ? `${management.address}, port ${String(management.port)}` : null }
  return (
    <Facts
      facts={{
        Kind: kindOf(resource),
        State: <StatusTag state={resource.lifecycle} states={LIFECYCLES} />,
        'Whole name': <IdText id={resource.dn} whole />,
        ...(isWhole ? Object.fromEntries(Object.entries({ Name: resource.name, ...written }).filter(([, value]) => value)) : {}),
        ...Object.fromEntries(Object.entries(planned).map(([name, value]) => [name, String(value)])),
        Changed: <When at={resource.updatedAt} />,
      }}
    />
  )
}

function matching(version: number) {
  return { headers: { 'If-Match': `"${String(version)}"` } }
}

function useChange({ id, version }: Resource) {
  const changed = useChanged()
  return useMutation({
    mutationFn: ({ seen = version, ...wanted }: ResourceChange & { seen?: number | undefined }) => changeResource(id, wanted, matching(seen)),
    onSuccess: changed,
  })
}

function Steps({ resource }: { resource: Resource }) {
  const change = useChange(resource)
  const changed = useChanged()
  const remove = useMutation({ mutationFn: () => removeResource(resource.id, matching(resource.version)), onSuccess: changed })
  const step = STEPS[resource.lifecycle]
  return (
    <>
      {change.error ? <StateView kind="error" title="The state was not changed" failure={asFailure(change.error)} /> : null}
      <Flex wrap gap="small" className="fl-steps">
        {step ? (
          <Button
            loading={change.isPending}
            onClick={() => {
              change.mutate({ lifecycle: step.to })
            }}
          >
            {step.action}
          </Button>
        ) : null}
        {resource.lifecycle === 'installed' ? null : (
          <ConfirmAction
            action="Remove resource"
            object={resource.name}
            effect="It leaves the network and cannot come back. Its history stays."
            onConfirm={() => remove.mutateAsync()}
          />
        )}
      </Flex>
    </>
  )
}

function Change({ resource }: { resource: Resource }) {
  const change = useChange(resource)
  const isElement = resource.kind === 'MANAGED_ELEMENT'
  const changed = useChanged()
  return (
    <FormPage<Typed>
      submit="Save resource"
      saved="Resource saved."
      initial={typedOf(resource)}
      onSave={(typed) => change.mutateAsync({ seen: typed.version, ...writtenOf(typed), ...(isElement ? { management: agentOf(typed) } : {}) })}
      onLoadNewer={async () => {
        const newer = await getResource(resource.id)
        await changed()
        return typedOf(newer)
      }}
    >
      <FormField name="version" label="Version" hidden>
        <Input />
      </FormField>
      <PlannedFields isElement={isElement} />
    </FormPage>
  )
}

export function Planned({ resource }: { resource: Resource }) {
  const { permissions } = useSession()
  const mayWrite = permissions.includes('inventory:write') && resource.lifecycle !== 'removed'
  return (
    <>
      <ResourceFacts resource={resource} isWhole={!mayWrite} />
      {mayWrite ? (
        <>
          <Steps key={resource.lifecycle} resource={resource} />
          <Change resource={resource} />
        </>
      ) : null}
    </>
  )
}
