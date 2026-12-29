# Faultline OSS

Faultline is an operations support system for telecom networks: it takes what network devices report, and is being built to turn it into alarms with a known cause, an affected service and a person who works on it.

**State**: under construction. Devices are registered and send signed traps, informs, syslog lines, over TLS too, and VES events. One thin path works end to end: a line of a registered device arrives over UDP, travels through Kafka, is stored in Postgres and shows in the browser. Everything else arrives one pull request at a time, and [CHANGELOG.md](CHANGELOG.md) says what is there.

> **Do not expose it.** It speaks HTTP without encryption and starts with invented logins. Every port is bound to `127.0.0.1`; keep it that way.

## Quick start

You need Linux with Python 3.10 or newer, and Docker with 5.5 GiB of memory free.

```
git clone https://github.com/ashrafulsh/faultline-oss.git && cd faultline-oss
scripts/up.sh core
```

Register two devices of the invented network and open <http://localhost:21100>:

```
scripts/seed.sh devices
```

Sign in. `scripts/passwords.sh` shows one invented login per role; `mira.holt` is an operator and needs no one-time code. Then let one of them say something:

```
scripts/sim.sh syslog NR-ACC-010 "link flap"
```

It is on the page within a few seconds. Lines of senders that nobody registered go to a quarantine: [connect a device](docs/connect-a-device.md).

`up.sh` checks memory and ports first, makes random passwords in `secrets/`, builds the images, and returns when every container is healthy. If something is missing it says so in one line and starts nothing. With Java 25 and Node 24 on the machine the build uses them, otherwise it runs in containers. `scripts/down.sh` stops the stack and keeps its data; `--delete-data` removes the data too.

## Services

| Service | Port | Job |
|---|---|---|
| gateway | 21100 | the only entry for browsers: signs people in, serves the pages |
| intake | 21102, 21132 | listens to the devices: VES events, syslog over TLS, and without a published port traps and syslog |
| inventory | none | knows the operators and their settings |
| fault | none | keeps what arrived |
| simnet | 21140 | a test tool, no part of the product: plays the network of two invented operators |

Two more follow. Why they are separate: [ADR-002](docs/adr/002-services.md). Who may see what: [access](docs/security/access.md). What travels between them: [events](docs/events.md). What each container uses: [memory](docs/memory.md). Traces, logs, dashboards and alerts: [observability](docs/observability.md). What was measured before the design: [spikes](docs/spikes.md).

## Look inside

```
scripts/sql.sh fault "select received_at, body from slice_event order by id desc limit 5"
scripts/topic.sh intake.raw-event.v4 1
scripts/topic.sh intake.raw-event.v4.dlt.fault-normaliser 5
scripts/queue.sh list
scripts/spool.sh drain
scripts/redis.sh --scan --pattern 'fl:sess:*'
```

## Break the network

```
scripts/sim.sh run fibre-cut-nr12
scripts/sim.sh truth <run>
scripts/sim.sh counters
```

The simulator tells 19 stories, from one cut fibre to a storm of 60,000 alarms, and writes down what truly happened: [the simulator](docs/simulator.md).

## Checks

```
scripts/check.sh            everything
scripts/check.sh --fast     without integration tests
scripts/scan.sh secrets|code|performance|files|images
```

They need Java 25, Node 24 and Python 3 on the machine, and Docker.

Browser tests against the running stack:

```
cd e2e && npm ci --ignore-scripts && npx playwright install chromium && npm test
```

## Limits

- The settings of an operator are stored and sent to every service. The features that follow them (SNMP, tickets, paging) are not built yet.
- While Kafka is down, `intake` keeps what arrives on the disk, up to 1 GiB; beyond that it drops and records how much. The system may also throw datagrams away before `intake` can read them: the number is known, but not whose they were.
- `intake` reads that number from `/proc/net/udp`, so it starts only on Linux or in a Linux container.
- Syslog over UDP has no login. Whoever can send from the address of a device can write in its name, so its events count as low trust. It is meant for a closed device network.
- Syslog over TLS does not read lists of revoked certificates. A stolen certificate is shut out by taking its common name out of the event source.
- Protection of the VES port against many slow connections ends at 200 connections and timeouts of 10 and 30 seconds. Put a proxy before it when strangers can reach it.
- The listeners for UDP are reachable only from the two device networks of the stack, where the simulator stands. Docker replaces the sender's address of anything that comes through a published port, and without that address no syslog line can be tied to its device.
- All data in this repository is invented.

## Licence

[Apache-2.0](LICENSE). Libraries and their licences: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Security problems: [SECURITY.md](SECURITY.md).
