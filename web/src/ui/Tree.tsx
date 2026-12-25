import { CaretDownOutlined, CaretRightOutlined } from '@ant-design/icons'
import { useState, type ReactNode } from 'react'

interface TreeItemProps {
  name: string
  about?: string
  chosen: boolean
  onChoose: () => void
  below?: () => ReactNode
}

export function Tree({ children }: { children: ReactNode }) {
  return <ul className="fl-tree">{children}</ul>
}

export function TreeItem({ name, about, chosen, onChoose, below }: TreeItemProps) {
  const [open, setOpen] = useState(false)
  return (
    <li>
      <div className="fl-tree-line">
        {below ? (
          <button
            type="button"
            className="fl-tree-turn"
            aria-expanded={open}
            aria-label={`What is in ${name}`}
            onClick={() => {
              setOpen(!open)
            }}
          >
            {open ? <CaretDownOutlined aria-hidden /> : <CaretRightOutlined aria-hidden />}
          </button>
        ) : null}
        <button
          type="button"
          className="fl-tree-name"
          title={about ? `${name}, ${about}` : name}
          aria-current={chosen ? 'true' : undefined}
          onClick={() => {
            setOpen(true)
            onChoose()
          }}
        >
          <span className="fl-one-line" dir="auto">
            {name}
          </span>
        </button>
      </div>
      {open && below ? below() : null}
    </li>
  )
}
