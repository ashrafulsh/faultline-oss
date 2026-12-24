import { readFileSync } from 'node:fs'
import { expect, test } from 'vitest'
import { color } from '../src/ui/theme'

const style = readFileSync('../deploy/compose/keycloak/theme/css/faultline.css', 'utf8')
const mark = readFileSync('../deploy/compose/keycloak/theme/css/mark.svg', 'utf8')
const own = [...style.matchAll(/--fl-([a-z-]+): (#[0-9a-f]{6})/g)]

test('the login page of Keycloak wears the dark colours of the product', () => {
  expect(own.length).toBeGreaterThan(8)
  for (const [, name = '', value] of own) {
    const token = name.replace(/-([a-z])/g, (_dash, letter: string) => letter.toUpperCase())
    expect({ name, value: value?.toUpperCase() }).toEqual({ name, value: color.dark[token as keyof typeof color.dark] })
  }
  expect(mark).toContain(color.dark.primary)
})

test('the login page uses no colour of its own', () => {
  expect(style.replaceAll(/--fl-[a-z-]+: #[0-9a-f]{6}/g, '')).not.toMatch(/#[0-9a-f]{3,8}\b(?!-)|rgb|hsl/)
})
