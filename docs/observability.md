# Observability

`scripts/up.sh full` also starts [grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm): a collector, Prometheus, Tempo and Grafana in one container. Grafana is at http://127.0.0.1:21120, login `admin`, the password stands in `secrets/grafana_admin`. With `scripts/up.sh core` nothing is sent and the services work the same. They also work the same when the collector is away: what cannot be sent is dropped.

Metrics and traces live in memory, at most 64 MB and 128 MB, and are gone when the container stops. This is for one computer. A real installation points `TELEMETRY_ADDRESS` at its own collector.

## Traces
A request keeps one trace from the gateway through the services, and further through the outbox, Kafka or RabbitMQ to the reader. The page shows its id with every error, and every audit entry holds it. In Grafana: Explore, Tempo, paste the id.

- Messages that travel together share one span for each trace and topic. There is no span for each message.
- Of the raw events that devices send, 1 in 1,000 carries a trace.
- `TRACE_SHARE` is the part of the traces that is kept, 0.1 unless set; the compose file sets 1. The last digits of the id decide, so all services keep the same ones. A span with an error is kept also when the rest of its trace is not, unless so many spans wait that the queue is full. The browser starts the trace and chooses its id, so a caller can choose whether its own requests are kept.
- A span only holds attributes from a fixed list. SQL is there with `?` for every value. Of an error only its class is there.

## Logs
One JSON object on each line, on the standard output of the container.

| Field | |
|---|---|
| `ts`, `level`, `service` | |
| `traceId` | when the line belongs to a trace |
| `tenantId` | when the work is done for one operator |
| `event` | `http.request`, `audit.broken`, or the class that wrote the line |
| `msg` | |
| `error` | class and stack trace |

Each request leaves one line `http.request` with the route, the status and the time in milliseconds. The route is the pattern, such as `/api/inventory/v1/tenants/{id}`, never the address itself. Health checks leave none, and neither do requests answered with 401: a stranger could otherwise push the useful lines out of the log. The metrics count them.

Passwords, tokens, communities, keys and logins inside an address are replaced by `***` before a line is written. What stands in a free text without a name in front of it cannot be recognised. Texts of alarms and devices are therefore not logged. A text longer than 16,000 characters loses its middle.

## Dashboards
Folder Faultline in Grafana, files in `deploy/observability/dashboards`.

| Dashboard | Shows |
|---|---|
| Overview | requests, failures and times of each service, slowest routes |
| Messaging | waiting and unread messages, messages put aside, audit entries without a seal |
| JVM and Postgres | heap, garbage collection, processor, connections |

## Alerts
Rules are in `deploy/observability/alerts.yaml`. They show in Grafana under Alerting; no message is sent anywhere until a contact point is set up.

| Alert | Fires when |
|---|---|
| [api-errors](runbooks/api-errors.md) | the goal of 99.9 percent is used up 14.4 times too fast in an hour, or 6 times in six hours |
| [outbox-waits](runbooks/outbox-waits.md) | a message waits longer than 60 seconds to be sent |
| [consumer-behind](runbooks/consumer-behind.md) | a reader has more than 1,000 unread events for five minutes |
| [dead-letters](runbooks/dead-letters.md) | a message was put aside |
| [audit-chain](runbooks/audit-chain.md) | the audit chain does not fit, or an entry has no seal after 60 seconds |
| [device-not-in-window](runbooks/device-not-in-window.md) | 20 messages of one device in five minutes had an old clock |
| [device-wrong-key](runbooks/device-wrong-key.md) | 11 messages of one device in a minute had a wrong digest |
| [login-change-overdue](runbooks/login-change-overdue.md) | a login has had an old and a new user for more than 14 days |
| [certificate-ending](runbooks/certificate-ending.md) | a certificate for syslog over TLS ends within 14 days: of an authority, of a connected device, or of Faultline |
| [intake-counts](runbooks/intake-counts.md) | a message of a device came in more than five minutes ago and was neither published, folded, refused nor counted as lost |
| [spool-filling](runbooks/spool-filling.md) | more than 100 MiB of events wait on the disk of `intake` for a minute |
| [intake-loss](runbooks/intake-loss.md) | a message that had come in was lost, or the system dropped one before it could be read |

[Events may be missing after a restart](runbooks/intake-restart.md) has no alert: each start of `intake` tells the operators by itself.
