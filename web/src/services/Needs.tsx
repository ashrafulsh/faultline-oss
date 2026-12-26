import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'
import {
  getResourceDependencies,
  getServiceDependencies,
  setResourceDependencies,
  setServiceDependencies,
  useGetResourceDependencies,
  useGetServiceDependencies,
  useListResources,
  useListServices,
  type Dependencies,
  type NetworkNode,
  type NodeType,
  type ResourcePage,
  type ServicePage,
} from '../../target/generated/inventory'
import { useChanged } from '../resources/network'
import { holderOf, KINDS, kindOf } from '../resources/words'
import { useSession } from '../session/session'
import { AmountInput, asFailure, Button, Flex, Input, SearchPick, StateView } from '../ui'

interface Dependent {
  type: NodeType
  id: string
}

interface Draft {
  key: string
  name: string
  minUp: number | null
  providers: NetworkNode[]
}

const FOUND = 20

function useNeeds({ type, id }: Dependent) {
  const ofResource = useGetResourceDependencies<Dependencies, Error>(id, { query: { enabled: type === 'RESOURCE' } })
  const ofService = useGetServiceDependencies<Dependencies, Error>(id, { query: { enabled: type === 'SERVICE' } })
  return type === 'RESOURCE' ? ofResource : ofService
}

function kindWord({ type, kind }: NetworkNode) {
  return type === 'SERVICE' ? 'Service' : (KINDS[kind as keyof typeof KINDS] ?? kind)
}

function Shown({ groups }: Pick<Dependencies, 'groups'>) {
  return groups.map(({ id, name, minUp, providers }) => (
    <section key={id} aria-label={name} className="fl-need">
      <h3>{name}</h3>
      <p>
        Needs {minUp} of {providers.length}
      </p>
      <ul className="fl-lines">
        {providers.map((provider) => (
          <li key={provider.id}>
            {provider.name} <span className="fl-muted">{kindWord(provider)}</span>
          </li>
        ))}
      </ul>
    </section>
  ))
}

function Provider({ withServices, taken, onPick }: { withServices: boolean; taken: Set<string>; onPick: (node: NetworkNode) => void }) {
  const [text, setText] = useState('')
  const wanted = { limit: FOUND }
  const isAsked = text.trim() !== ''
  const resources = useListResources<ResourcePage, Error>({ ...wanted, name: text.trim() }, { query: { enabled: isAsked } })
  const services = useListServices<ServicePage, Error>({ ...wanted, search: text.trim() }, { query: { enabled: isAsked && withServices } })
  const found: (NetworkNode & { label: string })[] = isAsked
    ? [
        ...(services.data?.items ?? []).map(({ id, name, code, kind }) => ({ type: 'SERVICE' as const, id, name, kind, label: `${name}, service ${code}` })),
        ...(resources.data?.items ?? [])
          .filter(({ kind }) => kind !== 'REGION' && kind !== 'SITE')
          .map((one) => ({ type: 'RESOURCE' as const, id: one.id, name: one.name, kind: one.kind, label: [one.name, kindOf(one), holderOf(one)].filter(Boolean).join(', ') })),
      ].filter(({ id }) => !taken.has(id))
    : []
  return (
    <SearchPick
      label={withServices ? 'Add a resource or service' : 'Add a resource'}
      options={found.map(({ id, label }) => ({ value: id, label }))}
      isLoading={isAsked && (resources.isFetching || services.isFetching)}
      onSearch={setText}
      onPick={(id) => {
        const node = found.find((one) => one.id === id)
        if (node) onPick({ type: node.type, id: node.id, name: node.name, kind: node.kind })
        setText('')
      }}
    />
  )
}

function faultOf(drafts: Draft[]) {
  const names = drafts.map(({ name }) => name.trim())
  if (names.some((name) => !/^\P{Cc}{1,80}$/u.test(name))) return 'Give every group a name with 1 to 80 characters.'
  if (new Set(names).size < names.length) return 'Give every group another name.'
  if (drafts.some(({ providers }) => providers.length === 0)) return 'Add something to every group, or remove the group.'
  if (drafts.some(({ minUp, providers }) => !minUp || !Number.isInteger(minUp) || minUp < 1 || minUp > providers.length)) return 'The number that has to work is between 1 and the size of the group.'
  return undefined
}

function placeOf(pointer: string, drafts: Draft[]) {
  const [, , group, , provider] = pointer.split('/')
  const draft = drafts[Number(group)]
  return (provider ? draft?.providers[Number(provider)]?.name : draft?.name) ?? 'Needs'
}

function GroupEditor({ draft, withServices, taken, onChange, onRemove }: { draft: Draft; withServices: boolean; taken: Set<string>; onChange: (next: Draft) => void; onRemove: () => void }) {
  const { name, minUp, providers } = draft
  const called = name.trim() || 'New group'
  return (
    <section aria-label={called} className="fl-need">
      <Flex gap="small" wrap align="center">
        <Input
          aria-label={`Name of the group ${called}`}
          className="fl-need-name"
          value={name}
          onChange={(event) => {
            onChange({ ...draft, name: event.target.value })
          }}
        />
        <span>needs</span>
        <AmountInput
          aria-label={`So many of ${called} have to work`}
          className="fl-need-least"
          value={minUp}
          onChange={(value) => {
            onChange({ ...draft, minUp: value })
          }}
        />
        <span>of {providers.length}</span>
        <Button danger onClick={onRemove}>
          Remove group
        </Button>
      </Flex>
      <ul className="fl-lines">
        {providers.map((provider) => (
          <li key={provider.id}>
            {provider.name} <span className="fl-muted">{kindWord(provider)}</span>{' '}
            <Button
              type="link"
              size="small"
              aria-label={`Take ${provider.name} out`}
              onClick={() => {
                onChange({ ...draft, providers: providers.filter(({ id }) => id !== provider.id) })
              }}
            >
              Take out
            </Button>
          </li>
        ))}
      </ul>
      <Provider
        withServices={withServices}
        taken={taken}
        onPick={(node) => {
          onChange({ ...draft, providers: [...providers, node] })
        }}
      />
    </section>
  )
}

function Editor({ of, standing, onEnd }: { of: Dependent; standing: Dependencies; onEnd: () => void }) {
  const changed = useChanged()
  const [seen, setSeen] = useState(standing.version)
  const [fault, setFault] = useState<string>()
  const draftsOf = ({ groups }: Dependencies): Draft[] => groups.map(({ id, name, minUp, providers }) => ({ key: id, name, minUp, providers }))
  const [drafts, setDrafts] = useState(() => (standing.groups.length > 0 ? draftsOf(standing) : [{ key: 'first', name: 'uplink', minUp: 1, providers: [] }]))
  const save = useMutation({
    mutationFn: () => {
      const body = { groups: drafts.map(({ name, minUp, providers }) => ({ name: name.trim(), minUp: minUp ?? 1, providers: providers.map(({ type, id }) => ({ type, id })) })) }
      const matching = { headers: { 'If-Match': `"${String(seen)}"` } }
      return of.type === 'RESOURCE' ? setResourceDependencies(of.id, body, matching) : setServiceDependencies(of.id, body, matching)
    },
    onSuccess: async () => {
      await changed()
      onEnd()
    },
  })
  const newer = useMutation({
    mutationFn: () => (of.type === 'RESOURCE' ? getResourceDependencies(of.id) : getServiceDependencies(of.id)),
    onSuccess: (now) => {
      setDrafts(draftsOf(now))
      setSeen(now.version)
      save.reset()
    },
  })
  const taken = new Set([of.id, ...drafts.flatMap(({ providers }) => providers.map(({ id }) => id))])
  const failure = save.error ? asFailure(save.error) : undefined
  return (
    <>
      {drafts.map((draft) => (
        <GroupEditor
          key={draft.key}
          draft={draft}
          withServices={of.type === 'SERVICE'}
          taken={taken}
          onChange={(next) => {
            setDrafts((before) => before.map((one) => (one.key === draft.key ? next : one)))
          }}
          onRemove={() => {
            setDrafts((before) => before.filter((one) => one.key !== draft.key))
          }}
        />
      ))}
      {fault ? (
        <p role="alert" className="fl-danger">
          {fault}
        </p>
      ) : null}
      {failure ? <StateView kind="error" title={failure.status === 412 ? 'Somebody changed this in the meantime' : 'Not saved'} failure={failure} /> : null}
      {failure?.faults ? (
        <ul className="fl-lines fl-danger">
          {failure.faults.map(({ pointer, detail }) => (
            <li key={pointer}>
              {placeOf(pointer, drafts)}: {detail}
            </li>
          ))}
        </ul>
      ) : null}
      <Flex gap="small" wrap>
        {failure?.status === 412 ? (
          <Button
            loading={newer.isPending}
            onClick={() => {
              newer.mutate()
            }}
          >
            Load the newer version
          </Button>
        ) : null}
        <Button
          type="primary"
          loading={save.isPending}
          onClick={() => {
            const found = faultOf(drafts)
            setFault(found)
            if (!found) save.mutate()
          }}
        >
          Save needs
        </Button>
        <Button
          onClick={() => {
            setDrafts((before) => [...before, { key: crypto.randomUUID(), name: '', minUp: 1, providers: [] }])
          }}
        >
          Add group
        </Button>
        <Button onClick={onEnd}>Leave as it was</Button>
      </Flex>
    </>
  )
}

export function Needs({ of, isOpen }: { of: Dependent; isOpen: boolean }) {
  const { permissions } = useSession()
  const [isEdited, setIsEdited] = useState(false)
  const { data, error, refetch } = useNeeds(of)
  if (error && !data) return <StateView kind="error" title="The needs cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the needs" />
  if (isEdited) {
    return (
      <Editor
        of={of}
        standing={data}
        onEnd={() => {
          setIsEdited(false)
        }}
      />
    )
  }
  return (
    <>
      {data.groups.length === 0 ? (
        <StateView kind="empty" title="Nothing is written down yet">
          <p>What it stands in and what powers it counts without being listed here.</p>
        </StateView>
      ) : (
        <Shown groups={data.groups} />
      )}
      {isOpen && permissions.includes('inventory:write') ? (
        <Button
          onClick={() => {
            setIsEdited(true)
          }}
        >
          Change needs
        </Button>
      ) : null}
    </>
  )
}
