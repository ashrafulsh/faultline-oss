import { MenuOutlined } from '@ant-design/icons'
import { Button, Drawer } from 'antd'
import { use, useState, type ReactNode } from 'react'
import { NavLink } from 'react-router'
import { LookContext } from './settings'

export interface Area {
  label: string
  pages: { to: string; label: string }[]
}

interface AppFrameProps {
  areas: Area[]
  account?: ReactNode
  notice?: ReactNode
  children: ReactNode
}

export function Mark() {
  return (
    <svg className="fl-mark" viewBox="0 0 32 20" aria-hidden="true">
      <path d="M1 5h13l4 10h13" />
    </svg>
  )
}

function Shift() {
  return (
    <svg className="fl-shift" viewBox="0 0 10 40" preserveAspectRatio="none" aria-hidden="true">
      <path d="M1 0v4l7 6v20l-7 6v4" />
    </svg>
  )
}

function Pages({ areas, onChoose }: { areas: Area[]; onChoose?: () => void }) {
  return areas.map(({ label, pages }) => (
    <ul key={label} aria-label={label} className="fl-area">
      {pages.map((page) => (
        <li key={page.to}>
          <NavLink to={page.to} onClick={onChoose}>
            {page.label}
            <Shift />
          </NavLink>
        </li>
      ))}
    </ul>
  ))
}

function LookSwitch() {
  const { look, change } = use(LookContext)
  const other = look === 'dark' ? 'light' : 'dark'
  return (
    <Button
      type="text"
      size="small"
      onClick={() => {
        change(other)
      }}
    >
      {other === 'light' ? 'Light colours' : 'Dark colours'}
    </Button>
  )
}

export function AppFrame({ areas, account, notice, children }: AppFrameProps) {
  const [open, setOpen] = useState(false)
  const close = () => {
    setOpen(false)
  }
  const end = (
    <div className="fl-rail-end">
      {account}
      <LookSwitch />
    </div>
  )
  return (
    <div className="fl-frame">
      <a className="fl-skip" href="#content">
        Skip to content
      </a>
      <header className="fl-rail">
        <Button
          className="fl-menu-button"
          type="text"
          icon={<MenuOutlined aria-hidden />}
          aria-label="Open the menu"
          onClick={() => {
            setOpen(true)
          }}
        />
        <span className="fl-brand">
          <Mark />
          Faultline
        </span>
        <nav aria-label="Main" className="fl-wide-only">
          <Pages areas={areas} />
        </nav>
        <div className="fl-wide-only fl-rail-foot">{end}</div>
      </header>
      <Drawer title="Menu" placement="left" size={280} open={open} onClose={close}>
        <nav aria-label="Main" className="fl-menu">
          <Pages areas={areas} onChoose={close} />
        </nav>
        {end}
      </Drawer>
      <main id="content" className="fl-content" tabIndex={-1}>
        <div role="status" className="fl-announced">
          {notice}
        </div>
        {children}
      </main>
    </div>
  )
}
