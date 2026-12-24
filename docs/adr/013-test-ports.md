# ADR-013: Tests use random ports

Status: accepted, 2026-12-24

## Context

The stack publishes fixed ports between 21100 and 21199 on `127.0.0.1`. Integration tests start their own Postgres and Kafka, often while the stack runs, and several modules test at once.

## Decision

Docker chooses a free port for a container of a test. Kafka has to announce its own address, so its container waits for that port before it starts Kafka. Only Keycloak needs its address before its container exists; we choose that one between 22000 and 32000. The ports exist only during the test.

## Rejected

- **Fixed test ports**: two modules, or a test and the stack, would collide.
- **Ports of the system's own range for outgoing connections, where we choose**: another program can take the port between our choice and the start of the container.

## Consequences

Nothing outside a test may expect a test container at an address. A guard refuses a published port of the stack outside its range.
