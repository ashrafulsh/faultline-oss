# ADR-013: Tests use random ports

Status: accepted, 2026-12-24

## Context

The stack publishes fixed ports between 21100 and 21199 on `127.0.0.1`. Integration tests start their own Postgres and Kafka, often while the stack runs, and several modules test at once.

## Decision

Containers of a test publish random ports, chosen by us between 22000 and 32000 where the port must be known before the container starts (Kafka announces its own address). They exist only during the test.

## Rejected

- **Fixed test ports**: two modules, or a test and the stack, would collide.
- **Ports of the system's own range for outgoing connections**: another program can take the port between our choice and the start of the container.

## Consequences

Nothing outside a test may expect a test container at an address. A guard refuses a published port of the stack outside its range.
