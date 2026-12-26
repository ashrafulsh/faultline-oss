# ADR-010: The map is a drawing of the network, not of the country

Status: accepted, 2026-12-26

## Context

An operator wants to see how a router hangs together with its neighbours. Kilometres say little about that: two routers in one building may have nothing to do with each other. Map tiles come from a server of somebody else, which a console in a closed network cannot reach and which would learn what the operator looks at.

## Decision

**One region at a time, without tiles.** The core stands in the middle, aggregation routers around it, and whatever hangs on them fans out behind. Elements that are joined to nothing stand in rows below. A fibre is drawn as one line between the two elements it joins, a cable between two ports likewise.

**The service places, the browser draws.** The layout is computed in the inventory service from roles, names and lines, so the same network always gives the same picture. The place of an element is stored as soon as it is joined to something; before that it waits in the rows below. A new element is placed beside the neighbour it hangs on, and nothing that has a place moves, because people remember where a router is.

**At most 800 elements.** A larger region is shown by sites, and the page says so. A site takes the sign of its highest element.

**Cytoscape.js behind one component.** `TopologyMap` is the only file that knows it. It is loaded with the map and weighs 135 KiB, so no other page pays for it.

**A picture is not enough.** Signs differ in shape and not only in colour, each element can be found by its name, and "Show as table" gives the same elements with the same neighbours to people who cannot use the picture.

## Rejected

- **Tiles of a public map server**: a foreign request from every console, and no answer in a closed network.
- **A layout with forces in the browser**: another picture after each load, and seconds of work for 800 elements.
- **Positions typed in by people**: 1,200 elements that nobody has time for.

## Consequences

- When a region is rebuilt, its picture keeps the old places. Moving an element by hand is not offered yet.
- The first view of a region writes its places, so a reader causes a write in the database.
