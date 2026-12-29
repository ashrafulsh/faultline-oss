import { ClockCircleOutlined, WarningOutlined } from '@ant-design/icons'
import type { ReactNode } from 'react'

export function Notice({ action, danger = false, children }: { action: ReactNode; danger?: boolean; children: ReactNode }) {
  return (
    <div className={`fl-notice${danger ? ' fl-notice-danger' : ''}`}>
      {danger ? <WarningOutlined aria-hidden /> : <ClockCircleOutlined aria-hidden />}
      <span>{children}</span>
      {action}
    </div>
  )
}
