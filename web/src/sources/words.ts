import type { EventSource, RejectionReason, SourceChannel, Trust } from '../../target/generated/intake'
import type { StateMap } from '../ui'

export const INTAKE = '/api/intake/v1/'

export function matching(version: number) {
  return { headers: { 'If-Match': `"${String(version)}"` } }
}

export const CHANNELS: Record<SourceChannel, string> = {
  SNMP_TRAP: 'Traps',
  SNMP_INFORM: 'Informs',
  SYSLOG_UDP: 'Syslog',
  SYSLOG_TLS: 'Syslog TLS',
  VES: 'VES',
}

export function isSyslog(channel: SourceChannel) {
  return channel === 'SYSLOG_UDP' || channel === 'SYSLOG_TLS'
}

export function isSnmp(channel: SourceChannel): channel is 'SNMP_TRAP' | 'SNMP_INFORM' {
  return channel === 'SNMP_TRAP' || channel === 'SNMP_INFORM'
}

export const TRUST = {
  HIGH: { word: 'Signed', tone: 'good' },
  LOW: { word: 'Low', tone: 'warn' },
} satisfies Record<Trust, StateMap[string]>

export const STATES = {
  off: { word: 'Switched off', tone: 'quiet' },
  clock: { word: 'Clock was reset?', tone: 'danger' },
  rejected: { word: 'Last one rejected', tone: 'warn' },
  silent: { word: 'Nothing came yet', tone: 'waiting' },
  heard: { word: 'Heard', tone: 'good' },
} satisfies StateMap

export function engineOf(typed: string) {
  return typed
    .trim()
    .replace(/^0x/i, '')
    .replaceAll(/[\s:.-]/g, '')
    .toLowerCase()
}

export const REASONS: Record<RejectionReason, string> = {
  BAD_DIGEST: 'It was not signed as its login demands. The device has other passphrases or protocols, or somebody else sent it.',
  DECRYPT: 'It could not be decrypted. Compare the privacy passphrase and protocol on the device with its login.',
  WRONG_SECRET: 'It came with a wrong password. Compare the password on the device with the last one that was made here.',
  NOT_IN_WINDOW: 'Its clock is behind the one that Faultline knows, so it could be an old message that somebody recorded.',
  UNKNOWN_USER: 'It had this engine ID, but another user name than the login.',
  UNSUPPORTED_LEVEL: 'It was not both signed and encrypted. Set the device to authPriv.',
  MALFORMED: 'It could not be read.',
  UNKNOWN_ENGINE: 'Nobody registered its engine ID.',
  UNREGISTERED: 'It was an inform where a trap is expected, or the other way round.',
}

export function rejectionOf({ lastEventAt, lastRejection }: EventSource) {
  if (!lastRejection) return undefined
  return lastEventAt && Date.parse(lastEventAt) > Date.parse(lastRejection.at) ? undefined : lastRejection
}

export function stateOf(source: EventSource): keyof typeof STATES {
  if (!source.enabled) return 'off'
  if (source.clockSuspect) return 'clock'
  if (rejectionOf(source)) return 'rejected'
  return source.lastEventAt ? 'heard' : 'silent'
}
