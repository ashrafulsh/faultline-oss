const DAY_MILLIS = 86_400_000
const FIRST = Date.parse('1000-01-01')
const LAST = Date.parse('9999-01-01')

function clockOf(at: number, zone: string) {
  const shown = new Intl.DateTimeFormat('sv-SE', { timeZone: zone, dateStyle: 'short', timeStyle: 'medium' }).format(at)
  return Date.parse(`${shown.replace(' ', 'T')}Z`)
}

export function startOfDay(day: string, zone: string, later = 0) {
  const wanted = Date.parse(`${day}T00:00:00Z`) + later * DAY_MILLIS
  if (!(wanted > FIRST && wanted < LAST)) return undefined
  const moments = [wanted - DAY_MILLIS, wanted + DAY_MILLIS].map((near) => wanted + near - clockOf(near, zone))
  return new Date(Math.min(...moments.filter((moment) => clockOf(moment, zone) >= wanted))).toISOString()
}
