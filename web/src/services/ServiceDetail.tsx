import { useMutation } from '@tanstack/react-query'
import { changeService, getService, removeService, type Service, type ServiceChange } from '../../target/generated/inventory'
import { useChanged } from '../resources/network'
import { useSession } from '../session/session'
import { asFailure, Button, ConfirmAction, Facts, Flex, FormField, FormPage, Input, StateView, StatusTag, Tabs, useAddress, When } from '../ui'
import { Needs } from './Needs'
import { ServiceFields, typedOf, writtenOf, type Typed } from './ServiceFields'
import { CRITICALITIES, SERVICE_KINDS, SERVICE_STATES, STEPS } from './words'

function matching(version: number) {
  return { headers: { 'If-Match': `"${String(version)}"` } }
}

function useChange({ id, version }: Service) {
  const changed = useChanged()
  return useMutation({
    mutationFn: ({ seen = version, ...wanted }: ServiceChange & { seen?: number | undefined }) => changeService(id, wanted, matching(seen)),
    onSuccess: changed,
  })
}

function Steps({ service }: { service: Service }) {
  const change = useChange(service)
  const changed = useChanged()
  const { change: go } = useAddress()
  const remove = useMutation({
    mutationFn: () => removeService(service.id, matching(service.version)),
    onSuccess: async () => {
      go({ open: undefined, tab: undefined }, { keepPlace: true, replace: true })
      await changed()
    },
  })
  const { state } = service
  return (
    <>
      {change.error ? <StateView kind="error" title="The state was not changed" failure={asFailure(change.error)} /> : null}
      <Flex wrap gap="small" className="fl-steps">
        {STEPS[state].map(({ to, action }) => (
          <Button
            key={to}
            loading={change.isPending}
            onClick={() => {
              change.mutate({ state: to })
            }}
          >
            {action}
          </Button>
        ))}
        {state === 'terminated' ? null : (
          <ConfirmAction action="End service" object={service.name} effect="An ended service cannot be started again." onConfirm={() => change.mutateAsync({ state: 'terminated' })} />
        )}
        {state === 'designed' || state === 'terminated' ? (
          <ConfirmAction action="Remove service" object={service.name} effect="It leaves the list and cannot come back. Its history stays." onConfirm={() => remove.mutateAsync()} />
        ) : null}
      </Flex>
    </>
  )
}

function Details({ service }: { service: Service }) {
  const { permissions } = useSession()
  const change = useChange(service)
  const changed = useChanged()
  const mayWrite = permissions.includes('inventory:write')
  const { name, code, kind, criticality, state, customerRef, updatedAt } = service
  const written = mayWrite ? {} : { Name: name, Kind: SERVICE_KINDS[kind], Criticality: CRITICALITIES[criticality], ...(customerRef ? { Customer: customerRef } : {}) }
  return (
    <>
      <Facts facts={{ Code: code, State: <StatusTag state={state} states={SERVICE_STATES} />, ...written, Changed: <When at={updatedAt} /> }} />
      {mayWrite ? (
        <>
          <Steps key={state} service={service} />
          <FormPage<Typed>
            submit="Save service"
            saved="Service saved."
            initial={typedOf(service)}
            onSave={(typed) => change.mutateAsync({ seen: typed.version, ...writtenOf(typed) })}
            onLoadNewer={async () => {
              const newer = await getService(service.id)
              await changed()
              return typedOf(newer)
            }}
          >
            <FormField name="version" label="Version" hidden>
              <Input />
            </FormField>
            <ServiceFields />
          </FormPage>
        </>
      ) : null}
    </>
  )
}

export function ServiceDetail({ service }: { service: Service }) {
  const { read, change } = useAddress()
  return (
    <Tabs
      activeKey={read('tab') ?? 'details'}
      onChange={(tab) => {
        change({ tab: tab === 'details' ? undefined : tab }, { keepPlace: true, replace: true })
      }}
      items={[
        { key: 'details', label: 'Details', children: <Details service={service} /> },
        { key: 'needs', label: 'Needs', children: <Needs of={{ type: 'SERVICE', id: service.id }} isOpen={service.state !== 'terminated'} /> },
      ]}
    />
  )
}
