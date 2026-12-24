import { ClockCircleOutlined } from '@ant-design/icons'
import type { ReactNode } from 'react'

export function Notice({ action, children }: { action: ReactNode; children: ReactNode }) {
  return (
    <div className="fl-notice">
      <ClockCircleOutlined aria-hidden />
      <span>{children}</span>
      {action}
    </div>
  )
}
