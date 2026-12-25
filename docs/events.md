# Events

Made from `contracts/events/` by `scripts/event-schemas.py --write`. A version may only gain optional fields; anything else is a new version. Readers ignore fields they do not know.

Every record carries the headers `message_id`, `tenant_id`, `type`, `schema_version` and `occurred_at`. Its key begins with the tenant. A record that cannot be read or belongs to no known tenant goes to `<topic>.dlt.<consumer group>` with the reason in `dlt-reason`. Only `inventory.tenant-changed.v1` may name a tenant that a service does not know yet.

## `intake.raw-event.v1`

A line exactly as a device sent it.

| Field | Kind | Always there | |
|---|---|---|---|
| `messageId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `receivedAt` | date-time | yes |  |
| `protocol` | one of `SYSLOG_UDP` | yes |  |
| `rawText` | string, at most 8,192 characters | yes |  |
| `truncated` | boolean | yes | The line was longer than rawText may be |

## `inventory.tenant-changed.v1`

An operator was made or changed: its whole state, the newest version counts.

| Field | Kind | Always there | |
|---|---|---|---|
| `tenantId` | uuid | yes |  |
| `slug` | string | yes |  |
| `name` | string, at most 80 characters | yes |  |
| `zone` | string | yes | Name of the time zone, such as Europe/Copenhagen |
| `status` | one of `ACTIVE`, `SUSPENDED` | yes |  |
| `settings` | object | yes | Only what differs from `contracts/tenant-settings.yaml` |
| `version` | integer | yes | Rises with every change |
