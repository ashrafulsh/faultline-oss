# Memory

Measured on 2026-12-25 with `docker stats` on Docker Desktop with 10 GiB, right after the browser tests: some twenty sign-ins and a handful of syslog lines. It is a value for a quiet system, not for a busy one; the load tests come later.

| Container | Limit in MiB | Used in MiB |
|---|---|---|
| gateway | 352 | 251 |
| intake | 512 | 169 |
| inventory | 448 | 228 |
| fault | 576 | 223 |
| postgres | 640 | 130 |
| redis | 96 | 12 |
| rabbitmq | 320 | 115 |
| kafka (heap 384) | 704 | 427 |
| keycloak | 704 | 568 |
| **total** | **4,352** | **2,123** |

The limits stand in `deploy/compose/compose.yaml`; a test compares their sum with the number `scripts/up.sh` asks for. The script wants 512 MiB more than the sum, inside the Docker machine and on the computer itself, and starts nothing when they are missing.

Each service may use 60% of its limit as Java heap (`-XX:MaxRAMPercentage=60`). The rest is for threads, buffers and compiled code.

RabbitMQ reads the memory of the whole machine, not its limit, so its watermark stands fixed at 180 MiB in `deploy/compose/rabbitmq/faultline.conf`.
