# Memory

Measured on 2026-12-24 with `docker stats` on Docker Desktop with 10 GiB, right after the browser tests: some twenty sign-ins and a handful of syslog lines. It is a value for a quiet system, not for a busy one; the load tests come later.

| Container | Limit in MiB | Used in MiB |
|---|---|---|
| gateway | 352 | 249 |
| intake | 512 | 168 |
| fault | 576 | 220 |
| postgres | 640 | 90 |
| redis | 96 | 13 |
| kafka (heap 384) | 704 | 424 |
| keycloak | 704 | 579 |
| **total** | **3,584** | **1,743** |

The limits stand in `deploy/compose/compose.yaml`; a test compares their sum with the number `scripts/up.sh` asks for. The script wants 512 MiB more than the sum, inside the Docker machine and on the computer itself, and starts nothing when they are missing.

Each service may use 60% of its limit as Java heap (`-XX:MaxRAMPercentage=60`). The rest is for threads, buffers and compiled code.
