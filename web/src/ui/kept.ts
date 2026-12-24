export function readKept(place: string): unknown {
  try {
    return JSON.parse(localStorage.getItem(place) ?? 'null')
  } catch {
    return null
  }
}

export function keep(place: string, value: unknown) {
  try {
    localStorage.setItem(place, JSON.stringify(value))
  } catch {
    return
  }
}
