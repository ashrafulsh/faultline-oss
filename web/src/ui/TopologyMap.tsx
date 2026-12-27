import type { Core, NodeSingular } from 'cytoscape'
import { Button, Flex } from 'antd'
import { use, useEffect, useEffectEvent, useRef, useState } from 'react'
import { StateView } from './StateView'
import { asFailure } from './failure'
import { NAME_GAP, placeNames } from './names'
import { LookContext } from './settings'
import { color, onMap, type Look } from './theme'

type Shape = 'diamond' | 'round-rectangle' | 'ellipse' | 'triangle' | 'rectangle' | 'pentagon' | 'hexagon'

export interface MapPart {
  id: string
  label: string
  x: number
  y: number
  looks: { shape: Shape; size: number; isNamed: boolean }
}

export interface MapLine {
  from: string
  to: string
}

interface TopologyMapProps {
  label: string
  parts: MapPart[]
  lines: MapLine[]
  chosen: string | null
  onChoose: (id: string | undefined) => void
}

const EDGE_OF_VIEW = 40
const CLOSE = 0.9
const LEAST_CLOSE = 0.35
const SMALLEST_NAME = 26
const WIDEST_NAME = 14
const STEP = 1.4

function fontsFor(names: string) {
  return Promise.allSettled([400, 600].map((weight) => document.fonts.load(`${String(weight)} ${String(onMap.part)}px ${onMap.font}`, names)))
}

function styleOf(look: Look) {
  const own = color[look]
  return [
    {
      selector: 'node',
      style: {
        shape: 'data(shape)' as 'ellipse',
        width: 'data(size)',
        height: 'data(size)',
        'background-color': own.muted,
        color: own.ink,
        'font-family': onMap.font,
        'font-size': onMap.part,
        label: 'data(label)',
        'text-valign': 'bottom' as const,
        'text-margin-y': 4,
        'text-wrap': 'ellipsis' as const,
        'text-max-width': '220px',
        'min-zoomed-font-size': onMap.hiddenBelow,
        'text-background-color': own.canvas,
        'text-background-opacity': 0.8,
        'overlay-opacity': 0,
      },
    },
    { selector: 'node[?named]', style: { 'background-color': own.ink, 'font-weight': 600, 'min-zoomed-font-size': onMap.never } },
    { selector: 'edge', style: { width: 1.5, 'line-color': own.edge, opacity: 0.8, 'curve-style': 'straight' as const, 'overlay-opacity': 0 } },
    { selector: '.far', style: { opacity: 0.25 } },
    { selector: 'node.far[!named]', style: { 'text-opacity': 0, 'text-background-opacity': 0 } },
    { selector: 'edge.near', style: { width: 3, 'line-color': own.primary, opacity: 1 } },
    { selector: 'node.near', style: { 'background-color': own.primary } },
    { selector: 'node.chosen', style: { 'background-color': own.primaryStrong, 'border-width': 5, 'border-color': own.primary, 'border-opacity': 0.5, 'min-zoomed-font-size': onMap.never, 'font-weight': 600 } },
  ]
}

const SIDES = {
  below: { halign: 'center', valign: 'bottom', x: 0, y: 1 },
  right: { halign: 'right', valign: 'center', x: 1, y: 0 },
  left: { halign: 'left', valign: 'center', x: -1, y: 0 },
  above: { halign: 'center', valign: 'top', x: 0, y: -1 },
} as const
const NAME_STYLE = 'font-size text-max-width text-halign text-valign text-margin-x text-margin-y text-opacity text-background-opacity'

function keepNamesReadable(map: Core) {
  if (map.destroyed()) return
  const size = Math.max(onMap.named / map.zoom(), SMALLEST_NAME)
  const spots = map
    .nodes('[?named], .near')
    .map((node) => ({ id: node.id(), name: String(node.data('label')), ...node.position(), half: node.width() / 2, rank: Number(node.hasClass('chosen')) + Number(node.hasClass('near')) }))
    .sort((one, other) => other.rank - one.rank || other.half - one.half)
  map.batch(() => {
    placeNames(spots, size).forEach(({ id, side }) => {
      const { halign, valign, x, y } = SIDES[side ?? 'below']
      map.getElementById(id).style({
        'font-size': size,
        'text-max-width': `${String(size * WIDEST_NAME)}px`,
        'text-halign': halign,
        'text-valign': valign,
        'text-margin-x': x * size * NAME_GAP,
        'text-margin-y': y * size * NAME_GAP,
        'text-opacity': side ? 1 : 0,
        'text-background-opacity': side ? 0.8 : 0,
      })
    })
  })
}

function closeTo(map: Core, node: NodeSingular) {
  const { x, y } = node.position()
  const box = node.closedNeighborhood().boundingBox()
  const across = Math.max(box.x2 - x, x - box.x1)
  const down = Math.max(box.y2 - y, y - box.y1)
  return Math.min(CLOSE, Math.max(LEAST_CLOSE, Math.min(map.width() / 2 / across, map.height() / 2 / down)))
}

function mark(map: Core, id: string | null) {
  map.batch(() => {
    map.nodes('.near').removeStyle(NAME_STYLE)
    map.elements().removeClass('near far chosen')
    keepNamesReadable(map)
    const node = map.getElementById(id ?? '')
    if (node.empty()) return
    const near = node.closedNeighborhood()
    map.elements().difference(near).addClass('far')
    near.addClass('near')
    node.addClass('chosen')
    keepNamesReadable(map)
  })
}

export function TopologyMap({ label, parts, lines, chosen, onChoose }: TopologyMapProps) {
  const { look } = use(LookContext)
  const place = useRef<HTMLDivElement>(null)
  const fitted = useRef<number>(undefined)
  const view = useRef<{ zoom: number; pan: { x: number; y: number } }>(undefined)
  const [map, setMap] = useState<Core>()
  const [error, setError] = useState<unknown>()
  const tapped = useEffectEvent(onChoose)
  const looks = useEffectEvent(() => styleOf(look))

  useEffect(() => {
    let isGone = false
    let made: Core | undefined
    Promise.all([import('cytoscape'), fontsFor(parts.map((part) => part.label).join(''))]).then(
      ([{ default: cytoscape }]) => {
        if (isGone || !place.current) return
        made = cytoscape({
          container: place.current,
          elements: [
            ...parts.map(({ id, label: name, x, y, looks: { shape, size, isNamed } }) => ({ data: { id, label: name, shape, size, named: isNamed }, position: { x, y } })),
            ...lines.map(({ from, to }) => ({ data: { id: `${from} ${to}`, source: from, target: to } })),
          ],
          layout: { name: 'preset', padding: EDGE_OF_VIEW },
          style: looks(),
          minZoom: 0.05,
          maxZoom: 3,
          autoungrabify: true,
          boxSelectionEnabled: false,
          autounselectify: true,
        })
        made.on('tap', (event) => {
          tapped(event.target === made ? undefined : (event.target as NodeSingular).isNode() ? (event.target as NodeSingular).id() : undefined)
        })
        const drawnMap = made
        let size = { width: made.width(), height: made.height() }
        fitted.current = made.zoom()
        if (view.current) made.viewport(view.current)
        keepNamesReadable(made)
        made.on('zoom', () => {
          keepNamesReadable(drawnMap)
        })
        made.on('resize', () => {
          const [across, down] = [drawnMap.width() - size.width, drawnMap.height() - size.height]
          size = { width: drawnMap.width(), height: drawnMap.height() }
          if (drawnMap.zoom() !== fitted.current) {
            drawnMap.panBy({ x: across / 2, y: down / 2 })
            return
          }
          drawnMap.fit(undefined, EDGE_OF_VIEW)
          fitted.current = drawnMap.zoom()
        })
        setMap(made)
      },
      (thrown: unknown) => {
        if (!isGone) setError(thrown)
      },
    )
    return () => {
      isGone = true
      if (made) view.current = { zoom: made.zoom(), pan: { ...made.pan() } }
      made?.destroy()
      setMap(undefined)
    }
  }, [parts, lines])

  useEffect(() => {
    map?.style(styleOf(look))
  }, [map, look])

  useEffect(() => {
    if (!map) return
    map.resize()
    mark(map, chosen)
    const node = map.getElementById(chosen ?? '')
    if (node.nonempty()) map.zoom(closeTo(map, node)).center(node)
  }, [map, chosen])

  if (error) return <StateView kind="error" title="The map cannot be drawn" failure={asFailure(error)} />

  const zoom = (factor: number) => {
    map?.zoom({ level: map.zoom() * factor, renderedPosition: { x: map.width() / 2, y: map.height() / 2 } })
  }
  return (
    <div className="fl-map">
      <div ref={place} role="img" aria-label={label} className="fl-map-ground" />
      <Flex gap="small" className="fl-map-tools">
        <Button
          onClick={() => {
            zoom(STEP)
          }}
        >
          Zoom in
        </Button>
        <Button
          onClick={() => {
            zoom(1 / STEP)
          }}
        >
          Zoom out
        </Button>
        <Button
          onClick={() => {
            map?.fit(undefined, EDGE_OF_VIEW)
            fitted.current = map?.zoom()
          }}
        >
          Show all
        </Button>
      </Flex>
    </div>
  )
}
