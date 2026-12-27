# Memory

Measured on 2026-12-25 with `docker stats` on Docker Desktop with 10 GiB, right after the browser tests of `scripts/up.sh full`: some twenty sign-ins and a handful of syslog lines. All services sent traces and metrics. The value of `inventory` is from 2026-12-26, after two imports of 27,574 rows, the browser tests and 123 questions about the network; its highest was 541 MiB. The value of `intake` is from 2026-12-27, with its database and the listener for traps, after the browser tests; its highest was 261 MiB. The value of `simnet` is from 2026-12-26, during the storm of 60,000 alarms; its highest was 260 MiB. The rest is a value for a quiet system, not for a busy one; the load tests come later.

| Container | Limit in MiB | Used in MiB |
|---|---|---|
| gateway | 352 | 281 |
| intake | 512 | 259 |
| inventory | 576 | 533 |
| fault | 576 | 258 |
| postgres | 640 | 139 |
| redis | 96 | 19 |
| rabbitmq | 320 | 114 |
| kafka (heap 384) | 704 | 431 |
| keycloak | 704 | 571 |
| simnet | 320 | 231 |
| **total of `core`** | **4,800** | **2,836** |
| otel-lgtm (only `full`) | 1,024 | 391 |
| **total of `full`** | **5,824** | **3,227** |

The limits stand in `deploy/compose/compose.yaml`; a test compares their sum with the number `scripts/up.sh` asks for. The script wants 512 MiB more than the sum, inside the Docker machine and on the computer itself, and starts nothing when they are missing.

Each service may use 45% of its limit as Java heap (`-XX:MaxRAMPercentage=45`). The rest is for classes, compiled code, threads and buffers. In `inventory` that rest was measured at about 250 MiB, and with 60% of heap the service stood at its limit; its heap holds about 125 MiB after a collection.

RabbitMQ reads the memory of the whole machine, not its limit, so its watermark stands fixed at 180 MiB in `deploy/compose/rabbitmq/faultline.conf`.

The collector keeps metrics and traces in memory: at most 256 MiB for its data, 128 MiB of traces waiting and 64 MiB of temporary files, all inside its limit.
