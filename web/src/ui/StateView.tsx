import { InfoCircleOutlined, LockOutlined, WarningOutlined } from '@ant-design/icons'
import { Button, Skeleton } from 'antd'
import type { ReactNode } from 'react'
import type { Failure } from './failure'
import { When } from './When'

type StateViewProps =
  | { kind: 'loading'; label: string; shape?: 'rows' | 'form' | 'text' }
  | { kind: 'empty'; title: string; children?: ReactNode }
  | { kind: 'error'; title: string; failure: Failure; onRetry?: (() => unknown) | undefined }
  | { kind: 'forbidden'; permission: string }
  | { kind: 'old'; since: string; failure: Failure; onRetry: () => unknown }

const BONES = { rows: 8, form: 3, text: 4 }

function Retry({ onRetry }: { onRetry: (() => unknown) | undefined }) {
  if (!onRetry) return null
  return (
    <Button
      onClick={() => {
        onRetry()
      }}
    >
      Retry
    </Button>
  )
}

export function Trace({ id }: { id: string | undefined }) {
  if (!id) return null
  return (
    <p className="fl-muted fl-trace">
      Trace id: {id}
    </p>
  )
}

export function StateView(props: StateViewProps) {
  switch (props.kind) {
    case 'loading':
      return (
        <div role="status" aria-label={props.label} className={`fl-bones fl-bones-${props.shape ?? 'text'}`}>
          {Array.from({ length: BONES[props.shape ?? 'text'] }, (_, bone) => (
            <Skeleton.Node key={bone} active />
          ))}
        </div>
      )
    case 'empty':
      return (
        <div className="fl-state">
          <p className="fl-state-title">{props.title}</p>
          {props.children}
        </div>
      )
    case 'error':
      return (
        <div role="alert" className="fl-state">
          <p className="fl-state-title fl-danger">
            <WarningOutlined aria-hidden /> {props.title}
          </p>
          <p>{props.failure.message}</p>
          <Retry onRetry={props.onRetry} />
          <Trace id={props.failure.traceId} />
        </div>
      )
    case 'forbidden':
      return (
        <div className="fl-state">
          <p className="fl-state-title">
            <LockOutlined aria-hidden /> You may not open this page
          </p>
          <p>
            It needs the permission <strong>{props.permission}</strong>. An administrator of your company can give it to you.
          </p>
        </div>
      )
    case 'old':
      return (
        <div role="alert" className="fl-old">
          <span>
            <InfoCircleOutlined aria-hidden /> Shown as of <When at={props.since} />. {props.failure.message}
          </span>
          <Retry onRetry={props.onRetry} />
        </div>
      )
  }
}
