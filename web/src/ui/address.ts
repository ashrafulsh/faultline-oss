import { useSearchParams } from 'react-router'

export const PLACE = 'cursor'

export function useAddress(prefix?: string) {
  const [params, setParams] = useSearchParams()
  const full = (name: string) => (prefix ? `${prefix}.${name}` : name)
  return {
    read: (name: string) => params.get(full(name)),
    change(next: Record<string, string | undefined>, { keepPlace = false, replace = false } = {}) {
      setParams(
        (before) => {
          const changed = new URLSearchParams(before)
          if (!keepPlace) changed.delete(full(PLACE))
          for (const [name, value] of Object.entries(next)) {
            if (value) changed.set(full(name), value)
            else changed.delete(full(name))
          }
          return changed
        },
        { replace },
      )
    },
  }
}
