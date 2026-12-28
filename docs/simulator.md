# The simulator

`tools/simnet` plays the network of the two invented operators. It answers SNMP polls for 220 devices, sends SNMPv3 traps and informs, syslog lines, VES events and performance files, breaks things on command, and writes down what it truly did. It is a test tool: no service of the product knows it or needs it.

## One story

```
scripts/sim.sh run fibre-cut-nr12
scripts/sim.sh state <run>
scripts/sim.sh truth <run>
scripts/sim.sh stop <run>
scripts/sim.sh counters
```

`--speed 60` plays an hour in a minute. The stories are the files in `tools/simnet/scenarios`:

| Story | What happens |
|---|---|
| `fibre-cut-nr12` | One fibre breaks: 9 alarms, all gone after 8 minutes |
| `power-site` | One power unit fails and takes nine elements; its own alarm comes last |
| `core-reload` | A core router restarts: 24 ports down, nine neighbours lose light, counters begin at 0 |
| `card-fail` | One card takes eight ports |
| `two-faults` | A cut fibre and a power failure in the same minute, unrelated |
| `flapping-port` | A port goes down and up 12 times in 6 minutes |
| `clear-first` | The end of a fault arrives 4 seconds before its begin |
| `dup-and-late` | One message in five comes twice, one in ten up to 90 seconds late |
| `silent-element` | A router stops talking |
| `storm-60k` | 50,000 alarms in 10 seconds, then 10,000 in 110 |
| `upgrade-goes-wrong` | Planned work leaves two ports down, and a neighbour outside the plan fails |
| `pm-normal`, `pm-late`, `pm-gap`, `pm-corrected`, `pm-suspect` | Performance files, in order or not |
| `counter-wrap` | A 32-bit counter passes its end, another starts again |
| `congestion` | A port is 90% full for an hour |
| `quiet-day` | One event a second for a day |

The truth of a run stands in a file before the first packet leaves. The product cannot read it; tests compare it with what the product concluded.

## One message

```
scripts/sim.sh trap NR-AGG-03 linkDown 1
scripts/sim.sh trap NR-AGG-03 unavailable
scripts/sim.sh trap NR-AGG-03 unavailable clear
scripts/sim.sh syslog NR-ACC-010 "link flap"
scripts/sim.sh ves NR-GNB-031 cellDown
scripts/sim.sh mute NR-ACC-018
```

VES events carry the password that `scripts/seed.sh devices` makes for NR-GNB-031. The simulator keeps it in memory only: after a restart run the script again, which makes a new one.

A muted element sends nothing and answers nothing, but its faults still begin and end. `scripts/sim.sh reset` stops every run and forgets every fault.

## A network that differs from the plan

`scripts/sim.sh up --drift` starts the simulator with 12 differences from the inventory: 3 devices missing, 2 nobody planned, 5 with another serial, model, vendor, name or port speed, and 2 fibres in the wrong port. They stand in `tools/simnet/scenarios/drift.yaml`.

## Limits

It sends only to `10.211.7.0/24` and `127.0.0.0/8` and does not start with any other target. The counters say what was sent, not what arrived: UDP gives no answer. An inform is counted once, and repeated up to three times after 5 seconds without an answer. No real vendor's behaviour is copied; the private traps use enterprise number 32473, which RFC 5612 keeps for examples.
