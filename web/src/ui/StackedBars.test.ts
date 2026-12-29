import { expect, test } from 'vitest'
import { roundTop } from './StackedBars'

test('the scale ends at a round number that holds the highest bar', () => {
  expect([0, 1, 3, 10, 11, 60_000, 200_001].map(roundTop)).toEqual([2, 2, 5, 10, 20, 100_000, 500_000])
})
