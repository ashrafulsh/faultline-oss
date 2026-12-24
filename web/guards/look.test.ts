import { expect, test } from 'vitest'
import { findLooks, looksOutsideTheTheme } from './look'

test.each([
  'const box = { color: "#123456" }',
  'const box = { fontSize: 13 }',
  '.box { font-size: 13px }',
  '.box { color: rgb(1 2 3) }',
  '.box { z-index: 5 }',
  "const box = { background: 'white' }",
  "const box = { backgroundColor: 'red' }",
  "const box = { borderColor: 'white' }",
  "const box = { border: '1px solid red' }",
  "const box = { color: 'crimson' }",
  '.box { border: 1px solid black }',
  '<Box zIndex={5} />',
  '<Box fontSize={13} />',
  '<Box color="red" />',
  "const box = { color: late ? 'red' : 'blue' }",
  'const box = { fontSize: small ? 12 : 14 }',
  '.box { font: 13px/1.5 serif }',
  '.box { font-size: .8em }',
  '.box { color: slategray }',
  '.box { background: lavender }',
  '.box { fill: firebrick }',
  '.box { color: rebeccapurple }',
  '.box { background: linear-gradient(to right, red, blue) }',
  "const box = { backgroundImage: 'linear-gradient(red, blue)' }",
  "<Chart colors={['red']} />",
  "context.fillStyle = 'red'",
  "context.strokeStyle = 'white'",
])('%s is refused outside the theme file', (line) => {
  expect(looksOutsideTheTheme(line)).toEqual([`1: ${line}`])
})

test.each(['.box { color: var(--fl-ink); font-size: var(--fl-text-13) }', "document.getElementById('root')", '<a href="#content">', '.box { color: inherit; border: 1px solid transparent; background: none }', "const box = { border: '0 solid var(--fl-line)' }", 'const red = 1', '.box { font: inherit }', '.box { z-index: var(--fl-layer-1) }', "const size = { fontSize: SIZES[0] }"])(
  '%s is allowed',
  (line) => {
    expect(looksOutsideTheTheme(line)).toEqual([])
  },
)

test('colours, sizes and layers exist only in the theme file', () => {
  expect(findLooks('src')).toEqual([])
})
