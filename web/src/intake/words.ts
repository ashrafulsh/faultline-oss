import type { AccountingMinute, LossRecord, LossRecordReason, UnownedMinute } from '../../target/generated/intake'
import type { Bar, Series } from '../ui'

export const REASONS: Record<LossRecordReason, string> = {
  QUEUE_FULL: 'More came at once than Faultline could take',
  LANE_LIMIT: 'The device sent far more than its share',
  SOCKET_DROP: 'The system threw messages away before Faultline read them',
  SPOOL_FULL: 'The disk for waiting events was full',
  SPOOL_CORRUPT: 'The event was damaged on the disk',
  REFUSED_BY_KAFKA: 'The event was too large to deliver',
  RESTART_GAP: 'Faultline was not listening',
}

export const BUCKETS: Series[] = [
  { name: 'published', title: 'Delivered', ink: 'primary' },
  { name: 'folded', title: 'Counted as repeats', ink: 'primary-soft' },
  { name: 'spooled', title: 'Waiting on the disk', ink: 'warn' },
  { name: 'rejected', title: 'Refused', ink: 'edge' },
  { name: 'dropped', title: 'Lost', ink: 'danger' },
]

export const NOBODYS: Series[] = [
  { name: 'unregistered', title: 'From unknown senders', ink: 'edge' },
  { name: 'damaged', title: 'Damaged on the disk', ink: 'warn' },
  { name: 'droppedByTheSystem', title: 'Thrown away by the system', ink: 'danger' },
]

const MINUTE = 60_000

export const RANGES: Record<string, { label: string; said: string; hours: number; minutes: number }> = {
  hour: { label: 'Last hour', said: 'last hour', hours: 1, minutes: 1 },
  shift: { label: 'Last 6 hours', said: 'last 6 hours', hours: 6, minutes: 5 },
  day: { label: 'Last 24 hours', said: 'last 24 hours', hours: 24, minutes: 15 },
}

export type Range = NonNullable<(typeof RANGES)[string]>

export function spanOf({ hours, minutes }: Range, now: number) {
  const step = minutes * MINUTE
  const to = Math.ceil((now + 1) / step) * step
  return { from: new Date(to - hours * 60 * MINUTE).toISOString(), to: new Date(to).toISOString() }
}

interface Span {
  from: string
  to: string
}

export function barsOf(lines: (AccountingMinute | UnownedMinute)[], series: Series[], { from, to }: Span, minutes: number, gaps: Span[] = []): Bar[] {
  const step = minutes * MINUTE
  const start = Date.parse(from)
  const bars = Array.from({ length: (Date.parse(to) - start) / step }, (_, place): Bar => {
    const at = start + place * step
    return { at: new Date(at).toISOString(), values: {}, isUnsure: gaps.some((gap) => Date.parse(gap.from) < at + step && Date.parse(gap.to) >= at) }
  })
  for (const line of lines) {
    const bar = bars[Math.floor((Date.parse(line.minute) - start) / step)]
    const counts: Record<string, unknown> = { ...line }
    if (bar && counts.gap === true) bar.isUnsure = true
    for (const { name } of bar ? series : []) {
      if (bar) bar.values[name] = (bar.values[name] ?? 0) + Number(counts[name])
    }
  }
  return bars
}

export const MOST_LOSSES = 1_000

export function gapsOf(losses: LossRecord[]) {
  return losses.filter(({ reason }) => reason === 'RESTART_GAP')
}

export function sumUp(losses: LossRecord[]) {
  const counted = losses.filter(({ count }) => count !== null)
  const sources = new Set(counted.map(({ sourceId }) => sourceId).filter(Boolean)).size
  return {
    count: counted.reduce((total, { count }) => total + (count ?? 0), 0),
    sources,
    span: spanning(counted),
    gap: spanning(gapsOf(losses)),
    gaps: gapsOf(losses).length,
    isCut: losses.length >= MOST_LOSSES,
    isUnowned: losses.some(({ reason }) => reason === 'SOCKET_DROP'),
  }
}

function spanning(losses: Span[]) {
  if (losses.length === 0) return undefined
  const sorted = (moments: string[]) => moments.toSorted((one, other) => Date.parse(one) - Date.parse(other))
  return { from: sorted(losses.map(({ from }) => from))[0] ?? '', to: sorted(losses.map(({ to }) => to)).at(-1) ?? '' }
}
