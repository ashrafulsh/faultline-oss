# Memory

Measured on 2026-12-24 with `docker stats`, ten minutes after `scripts/up.sh core`, on Docker Desktop with 10 GiB. In that time the stack got a handful of syslog lines, the browser tests, and a pause of Kafka and of Postgres. Keycloak was added later the same day and measured one minute after eight people signed in. It is a value for a quiet system, not for a busy one; the load tests come later.

| Container | Limit in MiB | Used in MiB |
|---|---|---|
| gateway | 352 | 167 |
| intake | 512 | 175 |
| fault | 576 | 201 |
| postgres | 640 | 64 |
| kafka (heap 384) | 704 | 408 |
| keycloak | 704 | 564 |
| **total** | **3,488** | **1,579** |

The limits stand in `deploy/compose/compose.yaml`; a test compares their sum with the number `scripts/up.sh` asks for. The script wants 512 MiB more than the sum, inside the Docker machine and on the computer itself, and starts nothing when they are missing.

Each service may use 60% of its limit as Java heap (`-XX:MaxRAMPercentage=60`). The rest is for threads, buffers and compiled code.
