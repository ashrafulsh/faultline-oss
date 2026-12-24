import { useEffect, type ReactNode } from 'react'

export function PageHeader({ title, action, children }: { title: string; action?: ReactNode; children?: ReactNode }) {
  useEffect(() => {
    document.title = `${title} - Faultline`
  }, [title])
  return (
    <header className="fl-page-header">
      <div>
        <h1>{title}</h1>
        {children}
      </div>
      {action}
    </header>
  )
}
