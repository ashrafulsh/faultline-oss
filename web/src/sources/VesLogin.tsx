import { useMutation } from '@tanstack/react-query'
import { makeVesSecret, type EventSource, type VesAccess, type VesSecret } from '../../target/generated/intake'
import { useChanged } from '../resources/network'
import { asFailure, Button, ConfirmAction, Facts, IdText, StateView } from '../ui'
import { INTAKE, matching } from './words'

export function VesLogin({ source: { id, name, version }, access: { url, userName, hasSecret } }: { source: EventSource; access: VesAccess }) {
  const changed = useChanged(INTAKE)
  const make = useMutation<VesSecret>({
    mutationFn: () => makeVesSecret(id, matching(version)),
    onSettled: changed,
    gcTime: 0,
  })
  const secret = make.data?.secret
  return (
    <section aria-label="Login of the device" className="fl-need">
      <h3>Set this on the device</h3>
      <Facts
        facts={{
          Address: <IdText id={url} whole />,
          'User name': <IdText id={userName} whole />,
          Password: secret ? <IdText id={secret} whole /> : hasSecret ? 'Made. It cannot be shown again.' : 'Not made yet. Nothing is accepted before.',
        }}
      />
      {secret ? <p role="status">Copy the password now. It is shown only this once.</p> : null}
      {hasSecret || secret ? (
        <ConfirmAction action="Make new password" object={name} effect="The password that the device uses now ends at once. Its events are refused until it has the new one." onConfirm={() => make.mutateAsync()} />
      ) : (
        <>
          {make.error ? <StateView kind="error" title="No password was made" failure={asFailure(make.error)} /> : null}
          <Button
            type="primary"
            loading={make.isPending}
            onClick={() => {
              make.mutate()
            }}
          >
            Make password
          </Button>
        </>
      )}
    </section>
  )
}
