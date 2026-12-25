import type { PlannedManagement, Resource } from '../../target/generated/inventory'

export interface Typed {
  name: string
  version?: number
  vendor?: string | undefined
  model?: string | undefined
  serial?: string | undefined
  management?: { address?: string | undefined; port?: number | null | undefined } | undefined
}

const NAME = /^[^/=\p{Cc}]{1,120}$/u
const IPV4 = /^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$/
const SNMP = 161

function text(value: unknown) {
  return typeof value === 'string' ? value.trim() : ''
}

export function nameFault(value: unknown) {
  return NAME.test(text(value)) ? undefined : 'Write a name with 1 to 120 characters, without / and =.'
}

export function wordsFault(value: unknown) {
  return Array.from(text(value)).length > 80 ? 'Write at most 80 characters.' : undefined
}

export function serialFault(value: unknown) {
  return text(value) === '' || /^[A-Za-z0-9-]{4,40}$/.test(text(value)) ? undefined : 'Write 4 to 40 letters, digits or hyphens.'
}

export function addressFault(value: unknown) {
  const address = text(value)
  return address === '' || IPV4.test(address) || (/^[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*$/.test(address) && URL.canParse(`http://[${address}]`))
    ? undefined
    : 'Write an IPv4 or IPv6 address, not a name.'
}

export function portFault(value: unknown) {
  return value === null || value === undefined || (typeof value === 'number' && Number.isInteger(value) && value >= 1 && value <= 65_535) ? undefined : 'Write a whole number from 1 to 65,535.'
}

export function typedOf({ name, version, vendor, model, serial, management }: Resource): Typed {
  return {
    name,
    version,
    vendor: vendor ?? '',
    model: model ?? '',
    serial: serial ?? '',
    management: { address: management?.address ?? '', port: management?.port ?? SNMP },
  }
}

export function agentOf({ management }: Typed): PlannedManagement | null {
  const address = text(management?.address)
  return address ? { address, port: management?.port ?? SNMP } : null
}

export function writtenOf(typed: Typed) {
  return { name: text(typed.name), vendor: text(typed.vendor) || null, model: text(typed.model) || null, serial: text(typed.serial) || null }
}
