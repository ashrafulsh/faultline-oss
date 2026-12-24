# ADR-002: Six services

Status: accepted, 2026-12-24

## Context

The product listens to devices that never wait, keeps an inventory that everybody reads, survives alarm storms, stores measurements all day and gives people a place to work. These parts have different loads and different exposure.

## Decision

Six services, each with its own database and its own login on every store.

| Service | Does | Why it is separate |
|---|---|---|
| `gateway` | session, limits, headers, pages, routing | the only door for browsers, without a database |
| `intake` | receives from devices and polls them | faces the device network and holds device credentials; it must keep listening while everything else restarts |
| `inventory` | resources, services, topology | source of truth with few writes, read by all |
| `fault` | alarms and their cause | grows with alarm storms; a slow report must never delay it |
| `perf` | measurements and indicators | heavy steady writes and long queries |
| `opsdesk` | impact, tickets, on-call, notification, search | people work here; the only one that may call outside addresses |

`gateway`, `intake` and `fault` exist now. The others are created with the first feature that needs them.

A service never reads the database of another. They talk through Kafka, and through HTTP only where a person waits for the answer.

## Rejected

- **One application**: a report or a leak in the measurements would stop the intake of alarms, and the part that faces the devices would hold every credential.
- **One service per protocol or per screen**: more memory and more failure points than the loads ask for.

## Consequences

About 2.7 GiB of memory for the first three with their stores, see [memory](../memory.md). Data that crosses a border arrives later than it was written, and every consumer has to accept a message twice.
