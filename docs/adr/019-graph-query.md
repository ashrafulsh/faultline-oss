# ADR-019: What carries what is walked in Postgres and kept in Redis per state of the network

Status: accepted, 2026-12-26

## Context

An alarm on a router only means something when it is known which radio stations and services stand on it. The network has rings, services need for example 4 of 7 stations, and most of what depends on what is never written down: a port needs its card, an element needs one of its two power units.

## Decision

**One view of all edges.** `v_edge` joins what is stored (groups of services, `DEPENDS_ON`, `CARRIED_BY`) with what follows from the network (a part needs what it stands in, an element needs its power, a port needs its fibre). It runs with the rights of the caller, so row level security holds inside it. A site or a region is a place and not a provider.

**Groups.** Providers that stand in for each other form a group with `minUp`, the number that has to work. Groups of a service have tables of their own. Groups of a resource are `DEPENDS_ON` relations that carry the id, name and `minUp` of the group, so their history and their events are those of every other relation. A provider stands once under a dependent. A service may need a resource, a resource never needs a service.

**The walk.** One recursive statement collects pairs of node and level with `UNION`, so a pair is followed once and a ring ends at the wanted depth. It reads one level deeper than asked, only to know whether something was left out. A second statement reads the edges between the nodes found. The answer holds at most 5,000 nodes and says `DEPTH`, `NODES` or `EDGES` (more than 50,000) when it was cut.

**The state of the network.** `topology_version` rises with each change of a resource, a relation or a dependency, in the statement that also makes writers of one operator wait for each other. The version is part of the key in Redis, so an old answer is never found again and nothing has to be deleted. Entries live five minutes, and Redis removes the ones that end first when its memory is full; sessions live longer and stay.

**Many readers.** Readers of the same missing key in one service wait for the first one, which asks the database once. Without Redis every reader pays for the walk, so it goes four levels at most and the answer says how deep it went.

## Rejected

- **`CYCLE` of Postgres**: it only stops a path that meets itself. In a mesh the number of paths grows with every level, the pairs of node and level do not.
- **A graph database**: a further system with its own copy of the network, for questions of eight steps.
- **Walking in the service**: a round trip for every level.
- **Deleting keys after a change**: a reader that began before the change could write the old answer afterwards.

## Consequences

- Any change of the network makes all kept answers of that operator useless. That is right for a network that changes a few times an hour, and an import changes the version once for each batch.
- When Redis is full, the counters of sign-in attempts, which live a minute, go before the graphs. The lock of Keycloak after five wrong passwords does not depend on them.
- Two instances of the service may each ask the database once for the same key.
- Services never need each other in a ring; the change that would close one is refused. Rings of resources are allowed.
