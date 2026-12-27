import { expect, test } from 'vitest'
import { plain } from './plain'

test.each([
  ['link down on ä 😀', 'link down on ä 😀'],
  ['\u001B[31mred\n', '␛[31mred␊'],
  ['paid\u202Egpj.exe', 'paid<U+202E>gpj.exe'],
  ['a\u200Bb\uFEFFc\u2066d', 'a<U+200B>b<U+FEFF>c<U+2066>d'],
  ['\u007F\u0085\uFFFD', '<U+007F><U+0085><U+FFFD>'],
])('signs that a page would hide are written out: %j', (raw, shown) => {
  expect(plain(raw)).toBe(shown)
})
