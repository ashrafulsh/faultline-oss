import { Tooltip } from 'antd'
import { useSettings } from './settings'

const DAY: Intl.DateTimeFormatOptions = { year: 'numeric', month: '2-digit', day: '2-digit' }
const TIME: Intl.DateTimeFormatOptions = { ...DAY, hour: '2-digit', minute: '2-digit', second: '2-digit' }
const ONLY_A_DAY = /^\d{4}-\d{2}-\d{2}$/

function part(time: Date, timeZone: string, options: Intl.DateTimeFormatOptions, type: 'timeZoneName' | 'weekday') {
  return new Intl.DateTimeFormat('en-US', { timeZone, ...options }).formatToParts(time).find((piece) => piece.type === type)?.value ?? ''
}

export function When({ at, plain = false }: { at: string; plain?: boolean }) {
  const { zone } = useSettings()
  const time = new Date(at)
  if (ONLY_A_DAY.test(at) || Number.isNaN(time.getTime())) return <span className="fl-figures">{at}</span>
  const digits = (options: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat('sv-SE', { ...options, timeZone: zone }).format(time)
  const shown = `${digits(TIME)} ${part(time, zone, { timeZoneName: 'short' }, 'timeZoneName')}`
  const millis = String(time.getUTCMilliseconds()).padStart(3, '0')
  const exact = `${part(time, zone, { weekday: 'long' }, 'weekday')} ${digits(TIME)}.${millis} ${part(time, zone, { timeZoneName: 'longOffset' }, 'timeZoneName')}, ${zone}`
  if (plain) {
    return (
      <time className="fl-figures" dateTime={at} title={exact}>
        {shown}
      </time>
    )
  }
  return (
    <Tooltip title={exact} trigger={['hover', 'focus']}>
      <time className="fl-figures fl-when" dateTime={at} tabIndex={0}>
        {shown}
      </time>
    </Tooltip>
  )
}

export function ClockTime({ at }: { at: string }) {
  const { zone } = useSettings()
  const time = new Date(at)
  const shown = (options: Intl.DateTimeFormatOptions, moment = time) => new Intl.DateTimeFormat('sv-SE', { ...options, timeZone: zone }).format(moment)
  const isToday = shown(DAY) === shown(DAY, new Date())
  return (
    <time className="fl-figures" dateTime={at}>
      {shown(isToday ? { hour: '2-digit', minute: '2-digit', second: '2-digit' } : TIME)}
    </time>
  )
}
