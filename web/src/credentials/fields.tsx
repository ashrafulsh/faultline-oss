import type { AuthProtocol, KeyExtension, PrivacyProtocol } from '../../target/generated/intake'
import { choices } from '../resources/words'
import { Choice, FormField, Input } from '../ui'

export const SIGNING: Record<AuthProtocol, string> = {
  SHA_256: 'SHA-256',
  SHA_384: 'SHA-384',
  SHA_512: 'SHA-512',
  SHA_1: 'SHA-1, for old devices only',
}

export const ENCRYPTION: Record<PrivacyProtocol, string> = { AES_128: 'AES-128', AES_256: 'AES-256' }

export const EXTENSIONS: Record<KeyExtension, string> = {
  STANDARD: 'As in the standard draft (Blumenthal)',
  THREE_DES: 'As for 3DES (Reeder), used by Cisco',
}

export interface Secrets {
  authPassphrase?: string | undefined
  privacyPassphrase?: string | undefined
}

export function nameFault(value: unknown) {
  return typeof value === 'string' && /^\P{Cc}{1,80}$/u.test(value.trim()) ? undefined : 'Write a name with 1 to 80 characters.'
}

export function userFault(value: unknown) {
  return typeof value === 'string' && /^[A-Za-z0-9._-]{1,32}$/.test(value) ? undefined : 'Write 1 to 32 letters, digits, dots, - or _.'
}

function isPassphrase(value: unknown) {
  return typeof value === 'string' && /^[\x20-\x7E]{8,64}$/.test(value)
}

const WRONG = 'Write 8 to 64 letters, digits or signs of ASCII.'

export function PassphraseFields({ isKept = false }: { isKept?: boolean }) {
  const mayBeEmpty = ({ authPassphrase, privacyPassphrase }: Secrets) => isKept && !authPassphrase && !privacyPassphrase
  const kept = isKept ? 'Leave empty to keep the one that is stored.' : '8 to 64 characters. Nobody can read it here later.'
  return (
    <>
      <FormField name="authPassphrase" label="Passphrase for signing" help={kept} check={(value, all) => (isPassphrase(value) || mayBeEmpty(all) ? undefined : WRONG)}>
        <Input.Password autoComplete="new-password" />
      </FormField>
      <FormField
        name="privacyPassphrase"
        label="Passphrase for encryption"
        help={isKept ? kept : 'Must differ from the first one.'}
        check={(value, all) => {
          if (mayBeEmpty(all)) return undefined
          if (!isPassphrase(value)) return WRONG
          return value === all['authPassphrase'] ? 'Must differ from the passphrase for signing.' : undefined
        }}
      >
        <Input.Password autoComplete="new-password" />
      </FormField>
    </>
  )
}

export function LoginFields({ isKept = false }: { isKept?: boolean }) {
  return (
    <>
      <FormField name="userName" label="User name" help="As it stands on the device." check={userFault}>
        <Input autoCapitalize="none" autoComplete="off" spellCheck={false} />
      </FormField>
      <FormField name="authProtocol" label="Signing">
        <Choice options={choices(SIGNING)} />
      </FormField>
      <FormField name="privacyProtocol" label="Encryption">
        <Choice options={choices(ENCRYPTION)} />
      </FormField>
      <FormField name="keyExtension" label="How the device makes a long key" help="Matters for AES-256 only.">
        <Choice options={choices(EXTENSIONS)} />
      </FormField>
      <PassphraseFields isKept={isKept} />
    </>
  )
}
