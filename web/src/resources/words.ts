import type { ElementRole, Resource, ResourceKind } from '../../target/generated/inventory'
import type { StateMap } from '../ui'

export const ROWS = 50
export const MOST = 200

export const KINDS: Record<ResourceKind, string> = {
  REGION: 'Region',
  SITE: 'Site',
  RACK: 'Rack',
  POWER_UNIT: 'Power unit',
  MANAGED_ELEMENT: 'Network element',
  CARD: 'Card',
  PORT: 'Port',
  INTERFACE: 'Interface',
  CELL: 'Radio cell',
  FIBRE: 'Fibre',
  OPTICAL_PATH: 'Optical path',
  TUNNEL: 'Tunnel',
}

export const ROLES: Record<ElementRole, string> = {
  CORE_ROUTER: 'Core router',
  AGG_ROUTER: 'Aggregation router',
  ACCESS_ROUTER: 'Access router',
  GNODEB: '5G base station',
  OLT: 'Fibre exchange (OLT)',
  ONT_SHELF: 'Customer fibre shelf',
}

export const LIFECYCLES: StateMap = {
  planned: { word: 'Planned', tone: 'waiting' },
  installed: { word: 'Installed', tone: 'good' },
  pendingRemoval: { word: 'To be removed', tone: 'warn' },
  removed: { word: 'Removed', tone: 'quiet' },
}

const PARENTS: Record<ResourceKind, ResourceKind[]> = {
  REGION: [],
  SITE: ['REGION'],
  RACK: ['SITE'],
  POWER_UNIT: ['SITE', 'RACK'],
  MANAGED_ELEMENT: ['SITE', 'RACK'],
  CARD: ['MANAGED_ELEMENT'],
  PORT: ['CARD', 'MANAGED_ELEMENT'],
  INTERFACE: ['PORT', 'MANAGED_ELEMENT'],
  CELL: ['MANAGED_ELEMENT'],
  FIBRE: [],
  OPTICAL_PATH: [],
  TUNNEL: [],
}

export function choices<Name extends string>(words: Record<Name, string>) {
  return Object.entries<string>(words).map(([value, label]) => ({ value, label }))
}

export function kindsIn(place: Resource | undefined) {
  return choices(KINDS).filter(({ value }) => {
    const parents = PARENTS[value as ResourceKind]
    if (!place) return parents.length === 0
    return parents.includes(place.kind) && (value !== 'CELL' || place.role === 'GNODEB')
  })
}

export function isPlace({ kind }: Pick<Resource, 'kind'>) {
  return kind === 'REGION' || kind === 'SITE'
}

export function mayHold({ kind, role }: Resource) {
  return Object.entries(PARENTS).some(([child, parents]) => parents.includes(kind) && (child !== 'CELL' || role === 'GNODEB'))
}

export function holderOf({ dn }: Pick<Resource, 'dn'>) {
  return dn
    .split('/')
    .slice(0, -1)
    .map((part) => part.slice(part.indexOf('=') + 1))
    .join('/')
}

export function kindOf({ kind, role }: Pick<Resource, 'kind' | 'role'>) {
  return role ? ROLES[role] : KINDS[kind]
}
