import { Modal } from 'antd'
import type { ReactNode } from 'react'

export function Barrier({ title, action, children }: { title: string; action: ReactNode; children: ReactNode }) {
  return (
    <Modal open title={title} footer={action} closable={false} keyboard={false} mask={{ closable: false }} width={440}>
      {children}
    </Modal>
  )
}
