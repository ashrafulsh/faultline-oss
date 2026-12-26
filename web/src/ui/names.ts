export interface NameSpot {
  id: string
  name: string
  x: number
  y: number
  half: number
}

export interface NamePlace {
  id: string
  side: 'below' | 'right' | 'left' | 'above' | null
}

interface Box {
  left: number
  top: number
  right: number
  bottom: number
}

const LETTER = 0.62
const LINE = 1.25
export const NAME_GAP = 0.3

function around({ x, y, half }: NameSpot): Box {
  return { left: x - half, top: y - half, right: x + half, bottom: y + half }
}

function meet(one: Box, other: Box) {
  return one.left < other.right && other.left < one.right && one.top < other.bottom && other.top < one.bottom
}

function sidesOf({ name, x, y, half }: NameSpot, size: number) {
  const wide = name.length * size * LETTER
  const high = size * LINE
  const away = half + size * NAME_GAP
  const box = (left: number, top: number): Box => ({ left, top, right: left + wide, bottom: top + high })
  return [
    { side: 'below' as const, box: box(x - wide / 2, y + away) },
    { side: 'right' as const, box: box(x + away, y - high / 2) },
    { side: 'left' as const, box: box(x - away - wide, y - high / 2) },
    { side: 'above' as const, box: box(x - wide / 2, y - away - high) },
  ]
}

export function placeNames(spots: NameSpot[], size: number): NamePlace[] {
  const taken = spots.map(around)
  return spots.map((spot) => {
    const free = sidesOf(spot, size).find(({ box }) => !taken.some((other) => meet(box, other)))
    if (free) taken.push(free.box)
    return { id: spot.id, side: free?.side ?? null }
  })
}
