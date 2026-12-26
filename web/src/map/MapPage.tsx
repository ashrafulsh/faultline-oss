import { useEffect, useMemo, useRef } from 'react'
import { Link } from 'react-router'
import {
  useGetRegionMap,
  useGetTopology,
  useListResources,
  type MapNode,
  type RegionMap,
  type ResourcePage,
  type TopologyGraph,
} from '../../target/generated/inventory'
import { MOST, ROLES } from '../resources/words'
import { asFailure, Button, Choice, DataTable, Facts, Flex, PageHeader, SearchPick, StateView, TopologyMap, useAddress, type Column, type MapPart } from '../ui'

type Role = NonNullable<MapNode['role']>
type Around = Record<string, MapNode[]>

const RANKS = Object.keys(ROLES)
const LOOKS: Record<Role, MapPart['looks'] & { sign: string }> = {
  CORE_ROUTER: { shape: 'diamond', size: 64, isNamed: true, sign: 'M8 0 16 8 8 16 0 8Z' },
  AGG_ROUTER: { shape: 'round-rectangle', size: 44, isNamed: true, sign: 'M2 1h12a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H2a1 1 0 0 1-1-1V2a1 1 0 0 1 1-1Z' },
  ACCESS_ROUTER: { shape: 'pentagon', size: 26, isNamed: false, sign: 'M8 1 15 6.5 12.5 15h-9L1 6.5Z' },
  GNODEB: { shape: 'triangle', size: 26, isNamed: false, sign: 'M8 1 15 15H1Z' },
  OLT: { shape: 'hexagon', size: 24, isNamed: false, sign: 'M4.5 2h7L15 8l-3.5 6h-7L1 8Z' },
  ONT_SHELF: { shape: 'ellipse', size: 14, isNamed: false, sign: 'M8 4a4 4 0 1 1 0 8 4 4 0 0 1 0-8Z' },
}
const LEVELS = [
  { value: 'element', label: 'Network elements' },
  { value: 'site', label: 'Sites' },
]
const SERVICES_NAMED = 12

function rankOf({ role }: MapNode) {
  return role === null ? RANKS.length : RANKS.indexOf(role)
}

function roleWord({ role, elements }: MapNode, isSite: boolean) {
  if (isSite) return elements === 1 ? '1 network element' : `${String(elements)} network elements`
  return role === null ? 'Network element' : ROLES[role]
}

function neighboursOf({ nodes, links }: RegionMap): Around {
  const byId = new Map(nodes.map((node) => [node.id, node]))
  const around: Around = Object.fromEntries(nodes.map(({ id }) => [id, []]))
  for (const { from, to } of links) {
    const [one, other] = [byId.get(from), byId.get(to)]
    if (one && other) {
      around[from]?.push(other)
      around[to]?.push(one)
    }
  }
  for (const near of Object.values(around)) near.sort((one, other) => rankOf(one) - rankOf(other) || one.name.localeCompare(other.name))
  return around
}

function Named({ title, nodes, onChoose }: { title: string; nodes: MapNode[]; onChoose: (id: string) => void }) {
  if (nodes.length === 0) return null
  return (
    <section aria-label={title}>
      <h3>
        {title} ({nodes.length})
      </h3>
      <ul className="fl-lines">
        {nodes.map((node) => (
          <li key={node.id}>
            <Button
              type="link"
              size="small"
              onClick={() => {
                onChoose(node.id)
              }}
            >
              {node.name}
            </Button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function Carried({ id }: { id: string }) {
  const { data, error, refetch } = useGetTopology<TopologyGraph, Error>('RESOURCE', id, { direction: 'downstream', depth: 4 })
  if (error) return <StateView kind="error" title="The services cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the services on it" />
  const services = data.nodes.filter(({ type }) => type === 'SERVICE')
  const title = 'Services on it'
  return (
    <section aria-label={title}>
      <h3>
        {title} ({services.length}
        {data.truncated ? ' or more' : ''})
      </h3>
      {services.length === 0 ? (
        <p>{data.truncated ? 'None within four steps. Further out there is more than is shown here.' : 'No service stands on it.'}</p>
      ) : (
        <ul className="fl-lines">
          {services.slice(0, SERVICES_NAMED).map((service) => (
            <li key={service.id}>
              <Link to={`/inventory/services?open=${service.id}`}>{service.name}</Link>
            </li>
          ))}
          {services.length > SERVICES_NAMED ? <li className="fl-muted">and {services.length - SERVICES_NAMED} more</li> : null}
        </ul>
      )}
    </section>
  )
}

function Part({ node, near, isSite, onChoose }: { node: MapNode; near: MapNode[]; isSite: boolean; onChoose: (id: string) => void }) {
  const rank = rankOf(node)
  return (
    <>
      <Facts facts={{ Kind: roleWord(node, isSite) }} />
      <Named title="Towards the core" nodes={near.filter((other) => rankOf(other) < rank)} onChoose={onChoose} />
      <Named title="Beside it" nodes={near.filter((other) => rankOf(other) === rank)} onChoose={onChoose} />
      <Named title="Further out" nodes={near.filter((other) => rankOf(other) > rank)} onChoose={onChoose} />
      {near.length === 0 ? <p>It is joined to nothing in this region.</p> : null}
      {isSite ? null : <Carried id={node.id} />}
      <p>
        <Link to={isSite ? `/inventory/resources?in=${node.id}` : `/inventory/resources?open=${node.id}`}>Show it under Resources</Link>
      </p>
    </>
  )
}

function Legend({ map }: { map: RegionMap }) {
  const roles = [...new Set(map.nodes.flatMap(({ role }) => (role === null ? [] : [role])))].sort((one, other) => RANKS.indexOf(one) - RANKS.indexOf(other))
  return (
    <ul className="fl-map-legend" aria-label={map.level === 'site' ? 'Signs, by the highest element at the site' : 'Signs'}>
      {roles.map((role) => (
        <li key={role}>
          <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden>
            <path d={LOOKS[role].sign} />
          </svg>
          {ROLES[role]}
        </li>
      ))}
    </ul>
  )
}

function Drawing({ map, around }: { map: RegionMap; around: Around }) {
  const { read, change } = useAddress()
  const chosen = read('open')
  const parts = useMemo(
    () => map.nodes.map(({ id, name, role, x, y }) => ({ id, label: name, x, y, looks: role === null ? LOOKS.ONT_SHELF : LOOKS[role] })),
    [map],
  )
  const choose = (id: string | undefined) => {
    change({ open: id }, { replace: true })
  }
  const node = map.nodes.find(({ id }) => id === chosen)
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    heading.current?.focus()
  }, [node?.id])
  return (
    <div className="fl-map-page">
      <div>
        <TopologyMap key={map.level} label={`Map of ${map.region}. Show as table brings the same as a list.`} parts={parts} lines={map.links} chosen={chosen} onChoose={choose} />
        <Legend map={map} />
      </div>
      {node ? (
        <aside aria-label={node.name} className="fl-map-panel">
          <Flex justify="space-between" align="center">
            <h2 ref={heading} tabIndex={-1}>
              {node.name}
            </h2>
            <Button
              onClick={() => {
                choose(undefined)
              }}
            >
              Close
            </Button>
          </Flex>
          <Part node={node} near={around[node.id] ?? []} isSite={map.level === 'site'} onChoose={choose} />
        </aside>
      ) : null}
    </div>
  )
}

function Listed({ map, around, answer }: { map: RegionMap; around: Around; answer: { dataUpdatedAt: number; refetch: () => unknown } }) {
  const { change } = useAddress()
  const isSite = map.level === 'site'
  const columns: Column<MapNode>[] = [
    { name: 'name', title: 'Name', type: 'text', width: 180, value: ({ name }) => name },
    { name: 'kind', title: isSite ? 'Stands there' : 'Kind', type: 'text', width: 190, value: (node) => roleWord(node, isSite) },
    { name: 'count', title: 'Neighbours', type: 'amount', value: ({ id }) => around[id]?.length ?? 0 },
    { name: 'near', title: 'Joined to', type: 'text', width: 420, value: ({ id }) => around[id]?.map(({ name }) => name).join(', ') },
  ]
  return (
    <DataTable
      name="map"
      label={`Map of ${map.region}`}
      answer={{ data: map.nodes, error: null, isPending: false, ...answer }}
      columns={columns}
      rowId={({ id }) => id}
      detail={{
        title: ({ name }) => name,
        body: (node) => (
          <Part
            node={node}
            near={around[node.id] ?? []}
            isSite={isSite}
            onChoose={(id) => {
              change({ open: id }, { replace: true })
            }}
          />
        ),
      }}
      empty={{ title: 'No elements in this region.' }}
    />
  )
}

function Region({ name }: { name: string }) {
  const { read, change } = useAddress()
  const level = read('level') === 'site' ? 'site' : 'element'
  const { data, error, refetch, dataUpdatedAt } = useGetRegionMap<RegionMap, Error>({ region: name, level })
  const around = useMemo(() => (data ? neighboursOf(data) : {}), [data])
  if (error && !data) return <StateView kind="error" title="The map cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" shape="rows" label="Loading the map" />
  if (data.nodes.length === 0) return <StateView kind="empty" title="No elements in this region." />
  const isTable = read('view') === 'table'
  return (
    <>
      <Flex wrap gap="small" className="fl-map-choices">
        <SearchPick
          label="Find on the map"
          options={data.nodes.map(({ id, name: label }) => ({ value: id, label }))}
          onPick={(id) => {
            change({ open: id }, { replace: true })
          }}
        />
        <Button
          onClick={() => {
            change({ view: isTable ? undefined : 'table' })
          }}
        >
          {isTable ? 'Show as map' : 'Show as table'}
        </Button>
      </Flex>
      {data.grouped ? <p>This region has more than 800 network elements, so its sites are shown.</p> : null}
      {isTable ? <Listed map={data} around={around} answer={{ dataUpdatedAt, refetch }} /> : <Drawing map={data} around={around} />}
    </>
  )
}

export function MapPage() {
  const { read, change } = useAddress()
  const { data, error, refetch } = useListResources<ResourcePage, Error>({ kind: 'REGION', limit: MOST })
  const regions = data?.items.map(({ name }) => name) ?? []
  const wanted = read('region')
  const region = wanted && regions.includes(wanted) ? wanted : regions[0]
  const choices = region ? (
    <Flex wrap gap="small">
      <Choice
        aria-label="Region"
        className="fl-map-choice"
        options={regions}
        value={region}
        onChange={(next) => {
          change({ region: next, open: undefined })
        }}
      />
      <Choice
        aria-label="Shown on the map"
        className="fl-map-choice"
        options={LEVELS}
        value={read('level') === 'site' ? 'site' : 'element'}
        onChange={(next) => {
          change({ level: next === 'element' ? undefined : next, open: undefined })
        }}
      />
    </Flex>
  ) : null
  return (
    <>
      <PageHeader title="Map" action={choices} />
      {region ? (
        <Region key={region} name={region} />
      ) : error ? (
        <StateView kind="error" title="The regions cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
      ) : data ? (
        <StateView kind="empty" title="No regions yet">
          <p>Import a file or load the demo network.</p>
        </StateView>
      ) : (
        <StateView kind="loading" shape="rows" label="Loading the regions" />
      )}
    </>
  )
}
