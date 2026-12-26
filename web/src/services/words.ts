import type { Criticality, ServiceKind, ServiceState } from '../../target/generated/inventory'
import type { StateMap } from '../ui'

export const SERVICE_KINDS: Record<ServiceKind, string> = {
  CUSTOMER: 'For customers',
  RESOURCE_FACING: 'Inside the network',
}

export const CRITICALITIES: Record<Criticality, string> = {
  emergency: 'Emergency',
  high: 'High',
  normal: 'Normal',
}

export const SERVICE_STATES = {
  designed: { word: 'Designed', tone: 'waiting' },
  active: { word: 'Active', tone: 'good' },
  suspended: { word: 'Suspended', tone: 'warn' },
  terminated: { word: 'Terminated', tone: 'quiet' },
} satisfies Record<ServiceState, StateMap[string]>

export const STEPS: Record<ServiceState, { to: ServiceState; action: string }[]> = {
  designed: [{ to: 'active', action: 'Start service' }],
  active: [{ to: 'suspended', action: 'Suspend service' }],
  suspended: [{ to: 'active', action: 'Start service again' }],
  terminated: [],
}
