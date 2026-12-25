import type { ReactNode } from 'react'

export function SplitPage({ label, side, children }: { label: string; side: ReactNode; children: ReactNode }) {
  return (
    <div className="fl-split">
      <nav aria-label={label} className="fl-split-side">
        {side}
      </nav>
      <div className="fl-split-main">{children}</div>
    </div>
  )
}
