# Spikes

Five small experiments, run before the design was built on them. Each has a number it must reach. The code is in `load/spikes/`; nothing of it is part of a service.

## Results

Measured on 2026-12-24. The number is the median of three runs.

| Spike | Must reach | Measured | Spread | Result |
|---|---|---|---|---|
| S1 metric store: rows written per second by 4 clients for 60 s, 20.2 million rows already there | 20,000 rows/s, every partition refused to the application by name | 78,037 rows/s, 14 of 14 partitions refused, a row for another tenant refused | 12% | pass |
| S2 traps: SNMPv3 with authentication and encryption, 200 engine ids, 5,000 per second for 20 s | none lost, none rejected, 100,000 in Kafka | 0 lost, 0 rejected, 100,000 in Kafka in each run; longest queue 117 of 20,000 | none | pass |
| S2 attack: 50,000 traps with unknown engine ids in between | the good ones unharmed | 100,000 good ones in Kafka, 50,000 refused | one run | pass |
| S2 loss: receive buffer of 4 KiB, listener stands still for 5 s, 2,000 traps | the loss is counted by the system | 137 received, 1,863 in the `drops` column, together 2,000 | one run | pass |
| S3 INFORM: answer only after Kafka has the event | the five behaviours below | all five | one run | pass |
| S4 correlation graph: 30,000 resources, 60,000 relations, 50 cycles, causes upstream to depth 8 | 2,000 queries/s on one thread, below 200 MiB heap | 351,498 queries/s, 5 MiB heap | 1% | pass |
| S5 live stream: 200 clients through the gateway, 4 updates per second each, 5 minutes | p95 at most 1 s, gateway below 352 MiB, no buffering | p95 10 ms, slowest 402 ms, none of 719,315 updates missing, no client cut off; gateway at most 347 MiB | 2 ms | pass |

S3 in detail, with `snmpinform` of net-snmp 5.9.5.2 (SHA-256, AES-128):

- An INFORM reaches us when the user is bound to our engine id, and nothing arrives when it is bound to the engine id of the device.
- While Kafka is stopped the sender gets no answer. It gets one after Kafka is back and has the event.
- Each repeat of the sender becomes one more event with the same request id, so the repeats can be recognised.
- After a restart of the receiver, with the boot counter one higher, a device that keeps running goes on by itself.
- A recorded trap sent again is refused when it is older than 150 s, but only if the receiver still knows the engine time. Without the stored time it is accepted.

## What was learned

1. **A Java service that receives datagrams must start with its full heap.** With the default the heap began at 8 MiB and the collector ran more than 3,600 times in one trap run. On a busy computer that was enough to fill the receive buffer: up to 24,181 of 100,000 traps were lost. With `-XX:InitialRAMPercentage=60` the collector needed a tenth of the time and nothing was lost.
2. **Loss is always visible.** In every failed run, received and dropped datagrams together made exactly the number that was sent.
3. **The read time limit of the gateway ends a live stream.** Spring's client on top of the JDK counts the limit from the start of the answer to its end, so 10 s cut every stream after 10 s. The spike ran with a limit of one hour. The live stream needs its own limit, the other routes keep theirs.
4. **The engine time of each device has to be stored**, or a restart opens a window for replayed traps.
5. **The gateway has little room left.** With 200 open streams its container came to 347 of 352 MiB, file cache included. It never reached the limit, but whoever adds to the gateway has to measure again.

## Conditions

One laptop with an Intel Core i5-1334U and 24 GB of memory, Docker Desktop 29.10.1 with 10 GiB and 12 cores. Java 25, Postgres 18.7 in 640 MiB, Kafka 4.4.0 in 704 MiB, SNMP4J 3.13.2.

The load generators ran in containers on the same laptop, and other programs were in use at the same time. After about ten seconds of full load the processor of this laptop lowers its clock, so S1 and S5 have a warm-up that is not counted. Read the numbers as "enough for the design", not as the limit of the software.

S1 ran once more later that day, with more programs open: 71,655 rows/s in the median and 47,245 in the slowest run. The three runs differ by 36%, so the script calls that series `UNSTABLE`. Its slowest run is still more than twice the number that is needed.

In S4 the generated network is regular and most searches stay small. A real network can be slower; the distance to the required number is more than a hundredfold.

## Run them

`load/spikes/run.sh s1`, and the same with `s2` to `s5`. Each run needs only Docker and Java 25, cleans up after itself and ends with `PASS`, `UNSTABLE` (the three runs differ by more than 20%) or `FAIL`. S5 needs the gateway image from `scripts/build.sh`. The lines of each run are kept in `load/spikes/target/runs/`.
