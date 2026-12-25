import type { ReactNode } from 'react'

export function Facts({ facts }: { facts: Record<string, ReactNode> }) {
  return (
    <dl className="fl-facts">
      {Object.entries(facts).flatMap(([name, fact]) => [
        <dt key={`${name} name`}>{name}</dt>,
        <dd key={`${name} fact`}>{fact}</dd>,
      ])}
    </dl>
  )
}
