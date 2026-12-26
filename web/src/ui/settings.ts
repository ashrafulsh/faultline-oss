import { createContext, use } from 'react'
import type { Look } from './theme'

export interface UiSettings {
  locale: string
  zone: string
  user: string
}

export const UiContext = createContext<UiSettings>({ locale: 'en-US', zone: 'UTC', user: 'nobody' })

export function useSettings() {
  return use(UiContext)
}

export const LookContext = createContext<{ look: Look; change: (look: Look) => void }>({ look: 'dark', change: () => undefined })

export const SETTLE_MILLIS = 300
