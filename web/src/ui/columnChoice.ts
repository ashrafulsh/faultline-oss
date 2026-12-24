import { useState } from 'react'
import { keep, readKept } from './kept'
import { useSettings } from './settings'

function read(place: string): string[] {
  const kept = readKept(place)
  return Array.isArray(kept) ? kept.filter((name) => typeof name === 'string') : []
}

export function useHiddenColumns(table: string) {
  const place = `fl.hidden.${useSettings().user}.${table}`
  const [kept, setKept] = useState(() => ({ place, hidden: read(place) }))
  if (kept.place !== place) setKept({ place, hidden: read(place) })
  return [
    kept.hidden,
    (next: string[]) => {
      setKept({ place, hidden: next })
      keep(place, next)
    },
  ] as const
}
