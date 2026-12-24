import 'antd/dist/reset.css'
import './fonts.css'
import './ui.css'
import { App, ConfigProvider } from 'antd'
import { use, useLayoutEffect, useMemo, useState, useSyncExternalStore, type ReactNode } from 'react'
import { keep, readKept } from './kept'
import { LookContext, UiContext, type UiSettings } from './settings'
import { antTheme, themeVariables, type Look } from './theme'

const LOOK = 'fl.look'

function browserSettings(): UiSettings {
  const { locale, timeZone } = Intl.DateTimeFormat().resolvedOptions()
  return { locale, zone: timeZone, user: 'nobody' }
}

const reducedMotion = () => matchMedia('(prefers-reduced-motion: reduce)')

function watchMotion(tell: () => void) {
  const wish = reducedMotion()
  wish.addEventListener('change', tell)
  return () => {
    wish.removeEventListener('change', tell)
  }
}

export function UiFor({ children, ...person }: Partial<UiSettings> & { children: ReactNode }) {
  return <UiContext value={{ ...use(UiContext), ...person }}>{children}</UiContext>
}

export function UiProvider({ children, ...given }: Partial<UiSettings> & { children: ReactNode }) {
  const [look, setLook] = useState<Look>(() => (readKept(LOOK) === 'light' ? 'light' : 'dark'))
  const still = useSyncExternalStore(watchMotion, () => reducedMotion().matches)
  const theme = useMemo(() => antTheme(look, !still), [look, still])
  useLayoutEffect(() => {
    document.documentElement.dataset['look'] = look
  }, [look])
  const change = (next: Look) => {
    setLook(next)
    keep(LOOK, next)
  }
  return (
    <UiContext value={{ ...browserSettings(), ...given }}>
      <LookContext value={{ look, change }}>
        <style href="faultline-theme" precedence="theme">
          {themeVariables}
        </style>
        <ConfigProvider theme={theme} wave={{ disabled: true }}>
          <App>{children}</App>
        </ConfigProvider>
      </LookContext>
    </UiContext>
  )
}
