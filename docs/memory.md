# Memory

Measured on 2026-12-25 with `docker stats` on Docker Desktop with 10 GiB, right after the browser tests of `scripts/up.sh full`: some twenty sign-ins and a handful of syslog lines. All services sent traces and metrics. It is a value for a quiet system, not for a busy one; the load tests come later.

| Container | Limit in MiB | Used in MiB |
|---|---|---|
| gateway | 352 | 281 |
| intake | 512 | 213 |
| inventory | 448 | 261 |
| fault | 576 | 258 |
| postgres | 640 | 139 |
| redis | 96 | 19 |
| rabbitmq | 320 | 114 |
| kafka (heap 384) | 704 | 431 |
| keycloak | 704 | 571 |
| **total of `core`** | **4,352** | **2,287** |
| otel-lgtm (only `full`) | 1,024 | 391 |
| **total of `full`** | **5,376** | **2,678** |

The limits stand in `deploy/compose/compose.yaml`; a test compares their sum with the number `scripts/up.sh` asks for. The script wants 512 MiB more than the sum, inside the Docker machine and on the computer itself, and starts nothing when they are missing.

Each service may use 60% of its limit as Java heap (`-XX:MaxRAMPercentage=60`). The rest is for threads, buffers and compiled code.

RabbitMQ reads the memory of the whole machine, not its limit, so its watermark stands fixed at 180 MiB in `deploy/compose/rabbitmq/faultline.conf`.

The collector keeps metrics and traces in memory: at most 256 MiB for its data, 128 MiB of traces waiting and 64 MiB of temporary files, all inside its limit.
