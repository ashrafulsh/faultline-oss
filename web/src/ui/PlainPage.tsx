import type { ReactNode } from 'react'
import { Mark } from './AppFrame'
import { PageHeader } from './PageHeader'

export function PlainPage({ title, children }: { title: string; children: ReactNode }) {
  return (
    <main className="fl-plain">
      <span className="fl-brand">
        <Mark />
        Faultline
      </span>
      <PageHeader title={title} />
      {children}
    </main>
  )
}
