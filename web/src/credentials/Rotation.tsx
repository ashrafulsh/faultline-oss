import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'
import { endCredentialRotation, startCredentialRotation, type CredentialProfile, type LoginGeneration, type NewCredentialRotation } from '../../target/generated/intake'
import { RequestFailed } from '../api/request'
import { useChanged, useSendOnce } from '../resources/network'
import { INTAKE, matching } from '../sources/words'
import { ConfirmAction, Facts, Flex, FormField, FormPage, Input, StateView, When } from '../ui'
import { PassphraseFields, userFault } from './fields'

const ENDS: Record<LoginGeneration, { action: string; anyway: string; effect: string }> = {
  NEXT: { action: 'End the change', anyway: 'End the change anyway', effect: 'The old user and its passphrases stop working. The new user stays.' },
  CURRENT: { action: 'Give the change up', anyway: 'Give the change up anyway', effect: 'The new user and its passphrases stop working. The old user stays.' },
}

function End({ profile, keep, isLast }: { profile: CredentialProfile; keep: LoginGeneration; isLast: boolean }) {
  const [lockedOut, setLockedOut] = useState<string>()
  const changed = useChanged(INTAKE)
  const end = useMutation({
    mutationFn: (lockOut: boolean) => endCredentialRotation(profile.id, { keep, lockOut }, matching(profile.version)),
    onSettled: changed,
  })
  const { action, anyway, effect } = ENDS[keep]
  const endUnlessLockedOut = async () => {
    try {
      await end.mutateAsync(false)
      return undefined
    } catch (failure) {
      if (!(failure instanceof RequestFailed) || failure.code !== 'devices-locked-out') throw failure
      setLockedOut(failure.message)
      return failure
    }
  }
  return (
    <>
      <ConfirmAction action={action} object={profile.name} effect={effect} harmless={isLast} onConfirm={endUnlessLockedOut} />
      {lockedOut ? (
        <div role="alert">
          <StateView kind="empty" title="Not every device is ready">
            <p>{lockedOut}</p>
            <ConfirmAction
              action={anyway}
              object={profile.name}
              effect={`${lockedOut} Nothing they send is accepted until somebody changes them.`}
              onConfirm={async () => {
                const refusal = await endUnlessLockedOut()
                if (!refusal) return
                if (refusal.message !== lockedOut) throw refusal
                await end.mutateAsync(true)
              }}
            />
          </StateView>
        </div>
      ) : null}
    </>
  )
}

function Start({ profile: { id } }: { profile: CredentialProfile }) {
  const changed = useChanged(INTAKE)
  const start = useSendOnce((wanted: NewCredentialRotation, headers) => startCredentialRotation(id, wanted, { headers }), JSON.stringify)
  return (
    <>
      <p>A device knows its passphrases by the user name, so new passphrases need a new user name. From the start both users are good. Then change the devices one after the other, and end the change here.</p>
      <FormPage<NewCredentialRotation>
        submit="Start the change"
        saved="The change has begun."
        onSave={async (wanted) => {
          await start.mutateAsync(wanted)
          await changed()
        }}
      >
        <FormField name="userName" label="New user name" check={userFault}>
          <Input autoCapitalize="none" autoComplete="off" spellCheck={false} />
        </FormField>
        <PassphraseFields />
      </FormPage>
    </>
  )
}

export function Rotation({ profile }: { profile: CredentialProfile }) {
  const { rotation, userName } = profile
  if (!rotation) return <Start profile={profile} />
  const { sources, seenSources, until } = rotation
  return (
    <>
      <p>Both users are good now. Give each device the new user and the new passphrases. Devices that send informs get a user of their own, which stands at the event source.</p>
      <Facts
        facts={{
          'Old user': userName,
          'New user': rotation.userName,
          'Seen with the new user': `${String(seenSources)} of ${String(sources)} sources`,
          'Alert from': <When at={until} />,
        }}
      />
      <Flex wrap gap="small" className="fl-steps">
        <End profile={profile} keep="NEXT" isLast={seenSources === sources} />
        <End profile={profile} keep="CURRENT" isLast={seenSources === 0} />
      </Flex>
    </>
  )
}
