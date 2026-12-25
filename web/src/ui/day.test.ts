import { expect, test } from 'vitest'
import { startOfDay } from './day'

test.each([
  ['2027-01-16', 'Europe/Copenhagen', 0, '2027-01-15T23:00:00.000Z'],
  ['2027-01-16', 'Europe/Copenhagen', 1, '2027-01-16T23:00:00.000Z'],
  ['2027-03-28', 'Europe/Copenhagen', 0, '2027-03-27T23:00:00.000Z'],
  ['2027-03-28', 'Europe/Copenhagen', 1, '2027-03-28T22:00:00.000Z'],
  ['2027-10-31', 'Europe/Copenhagen', 1, '2027-10-31T23:00:00.000Z'],
  ['2027-09-05', 'America/Santiago', 0, '2027-09-05T04:00:00.000Z'],
  ['2027-09-04', 'America/Santiago', 0, '2027-09-04T04:00:00.000Z'],
  ['2027-11-07', 'America/Havana', 0, '2027-11-07T04:00:00.000Z'],
  ['2027-07-01', 'America/Chicago', 0, '2027-07-01T05:00:00.000Z'],
  ['2027-07-01', 'Asia/Kathmandu', 0, '2027-06-30T18:15:00.000Z'],
])('%s in %s, %i days later, begins at %s', (day, zone, later, moment) => {
  expect(startOfDay(day, zone, later)).toBe(moment)
})

test.each(['', 'yesterday', '2027-13-01', '0002-01-15', '9999-12-31'])('%s is no day', (text) => {
  expect(startOfDay(text, 'UTC')).toBeUndefined()
})
