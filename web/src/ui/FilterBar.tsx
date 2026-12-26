import { Button, Input, Select } from 'antd'
import { useEffect, useEffectEvent, useId, useRef, useState } from 'react'
import { useAddress } from './address'
import { SETTLE_MILLIS } from './settings'

export type Filter =
  | { type: 'search'; name: string; label: string }
  | { type: 'day'; name: string; label: string }
  | { type: 'choice'; name: string; label: string; options: { value: string; label: string }[]; standard?: string }

export function narrows(filter: Filter) {
  return filter.type !== 'day' && !(filter.type === 'choice' && filter.standard)
}

interface FieldProps {
  id: string
  value: string
  onChange: (value: string) => void
}

function TypedField({ id, type, value, onChange }: FieldProps & { type: 'search' | 'date' }) {
  const [typed, setTyped] = useState(value)
  const [sent, setSent] = useState(value)
  const [seen, setSeen] = useState(value)
  if (value !== seen) {
    setSeen(value)
    if (value !== sent) {
      setSent(value)
      setTyped(value)
    }
  }
  const settle = useEffectEvent(() => {
    setSent(typed)
    onChange(typed)
  })
  useEffect(() => {
    if (typed === sent) return
    const timer = setTimeout(settle, SETTLE_MILLIS)
    return () => {
      clearTimeout(timer)
    }
  }, [typed, sent])
  return (
    <Input
      id={id}
      type={type}
      value={typed}
      onChange={(event) => {
        setTyped(event.target.value)
      }}
    />
  )
}

function FilterField({ filter, value, onChange }: { filter: Filter; value: string; onChange: (value: string) => void }) {
  const id = useId()
  return (
    <div className={`fl-filter fl-filter-${filter.type}`}>
      <label htmlFor={id}>{filter.label}</label>
      {filter.type !== 'choice' ? (
        <TypedField id={id} type={filter.type === 'day' ? 'date' : 'search'} value={value} onChange={onChange} />
      ) : (
        <Select
          id={id}
          allowClear={!filter.standard}
          placeholder="All"
          value={value || (filter.standard ?? null)}
          options={filter.options}
          onChange={(chosen: string | null | undefined) => {
            onChange(chosen ?? '')
          }}
        />
      )}
    </div>
  )
}

export function FilterBar({ filters, prefix }: { filters: Filter[]; prefix?: string | undefined }) {
  const { read, change } = useAddress(prefix)
  const [cleared, setCleared] = useState(0)
  const bar = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (cleared > 0) bar.current?.querySelector('input')?.focus()
  }, [cleared])
  return (
    <div role="search" className="fl-filters" ref={bar}>
      {filters.map((filter) => (
        <FilterField
          key={`${filter.name} ${String(cleared)}`}
          filter={filter}
          value={read(filter.name) ?? ''}
          onChange={(value) => {
            change({ [filter.name]: value }, { replace: filter.type !== 'choice' })
          }}
        />
      ))}
      {filters.some(({ name }) => read(name)) ? (
        <Button
          type="link"
          onClick={() => {
            setCleared(cleared + 1)
            change(Object.fromEntries(filters.map(({ name }) => [name, undefined])))
          }}
        >
          Clear filters
        </Button>
      ) : null}
    </div>
  )
}
