import { type Criticality, type Service, type ServiceKind } from '../../target/generated/inventory'
import { Choice, FormField, Input } from '../ui'
import { choices } from '../resources/words'
import { CRITICALITIES, SERVICE_KINDS } from './words'

export interface Typed {
  name: string
  code: string
  kind: ServiceKind
  criticality: Criticality
  customerRef?: string | undefined
  version?: number
}

function text(value: unknown) {
  return typeof value === 'string' ? value.trim() : ''
}

function lineFault(value: unknown) {
  return /^\P{Cc}{1,120}$/u.test(text(value)) ? undefined : 'Write a name with 1 to 120 characters.'
}

function codeFault(value: unknown) {
  return /^[A-Z0-9][A-Z0-9-]{2,39}$/.test(text(value)) ? undefined : 'Write 3 to 40 capital letters, digits or hyphens.'
}

function customerFault(value: unknown) {
  return /^\P{Cc}{0,120}$/u.test(text(value)) ? undefined : 'Write at most 120 characters.'
}

export function typedOf({ name, code, kind, criticality, customerRef, version }: Service): Typed {
  return { name, code, kind, criticality, customerRef: customerRef ?? '', version }
}

export function writtenOf({ name, code, kind, criticality, customerRef }: Typed) {
  return { name: text(name), code: text(code), kind, criticality, customerRef: text(customerRef) || null }
}

export function ServiceFields() {
  return (
    <>
      <FormField name="name" label="Name" check={lineFault}>
        <Input />
      </FormField>
      <FormField name="code" label="Code" help="Your own short name for it, such as VLD-BIZ-0042." check={codeFault}>
        <Input autoCapitalize="characters" spellCheck={false} />
      </FormField>
      <FormField name="kind" label="Kind">
        <Choice options={choices(SERVICE_KINDS)} />
      </FormField>
      <FormField name="criticality" label="Criticality">
        <Choice options={choices(CRITICALITIES)} />
      </FormField>
      <FormField name="customerRef" label="Customer" help="How you call the customer. Leave out names, addresses and numbers of persons." check={customerFault}>
        <Input />
      </FormField>
    </>
  )
}
