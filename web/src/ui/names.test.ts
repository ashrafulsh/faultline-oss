import { expect, test } from 'vitest'
import { placeNames, type NameSpot } from './names'

const spot = (id: string, x: number, y: number): NameSpot => ({ id, name: 'NR-AGG-01', x, y, half: 10 })

test('a name with room stands below its element', () => {
  expect(placeNames([spot('a', 0, 0), spot('b', 500, 0)], 20)).toEqual([
    { id: 'a', side: 'below' },
    { id: 'b', side: 'below' },
  ])
})

test('names of close elements go to different sides', () => {
  expect(placeNames([spot('a', 0, 0), spot('b', 60, 0)], 20)).toEqual([
    { id: 'a', side: 'below' },
    { id: 'b', side: 'right' },
  ])
})

test('a name covers no other element', () => {
  expect(placeNames([spot('a', 0, 0), spot('b', 0, 30)], 20)[0]).toEqual({ id: 'a', side: 'right' })
})

test('a name without room is left out', () => {
  const crowd = [-1, 0, 1].flatMap((down) => [-1, 0, 1].map((across) => spot(`${String(across)} ${String(down)}`, across * 24, down * 24)))
  const middle = placeNames(crowd, 20).find(({ id }) => id === '0 0')
  expect(middle).toEqual({ id: '0 0', side: null })
})
