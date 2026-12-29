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

## `intake.raw-event.v2`

One message of a registered event source.

| Field | Kind | Always there | |
|---|---|---|---|
| `messageId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `sourceId` | uuid | yes |  |
| `elementId` | uuid or empty | yes | The network element the source belongs to |
| `trust` | one of `HIGH`, `LOW` | yes | LOW for version 2c and SHA-1 |
| `channel` | one of `SNMP_TRAP` | yes |  |
| `receivedAt` | date-time | yes |  |
| `sourceTime` | date-time or empty | yes | The time the device names; traps name none |
| `sourceSeq` | object | yes | The restarts of the device and its time since the last one in hundredths of a second |
| `repeatCount` | integer | yes |  |
| `firstReceivedAt` | date-time | yes |  |
| `truncated` | boolean | yes | The message had more than 64 values or 32 KiB |
| `snmp` | object | yes | The trap and its values without sysUpTime and snmpTrapOID |

## `intake.raw-event.v3`

One message of a registered event source, by SNMP, syslog or VES.

| Field | Kind | Always there | |
|---|---|---|---|
| `messageId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `sourceId` | uuid | yes |  |
| `elementId` | uuid or empty | yes | The network element the source belongs to |
| `trust` | one of `HIGH`, `LOW` | yes | LOW for version 2c, SHA-1 and syslog over UDP |
| `channel` | one of `SNMP_TRAP`, `SNMP_INFORM`, `SYSLOG_UDP`, `SYSLOG_TLS`, `VES` | yes |  |
| `receivedAt` | date-time | yes |  |
| `sourceTime` | date-time or empty | yes | The time the device names; traps name none |
| `sourceSeq` | object | yes | The restarts of the device and its time since the last one in hundredths of a second for SNMP, the sequence and the id of the event for VES; empty for syslog |
| `repeatCount` | integer | yes |  |
| `firstReceivedAt` | date-time | yes |  |
| `truncated` | boolean | yes | A trap had more than 64 values or 32 KiB, a line more than 8,192 bytes |
| `snmp` | object or empty | yes | The trap and its values without sysUpTime and snmpTrapOID |
| `syslog` | object or empty | yes | A line of RFC 5424 or RFC 3164 |
| `ves` | object or empty | no | The VES event as the device sent it, in the ONAP Common Event Format 30.2.1 |

## `intake.raw-event.v4`

One message of a registered event source, or of the intake about one.

| Field | Kind | Always there | |
|---|---|---|---|
| `messageId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `sourceId` | uuid | yes |  |
| `elementId` | uuid or empty | yes | The network element the source belongs to |
| `trust` | one of `HIGH`, `LOW` | yes | LOW for version 2c, SHA-1 and syslog over UDP |
| `channel` | one of `SNMP_TRAP`, `SNMP_INFORM`, `SYSLOG_UDP`, `SYSLOG_TLS`, `VES`, `RESYNC`, `INTERNAL` | yes | INTERNAL is said by the intake itself and counts in no balance; RESYNC is an alarm list read again |
| `receivedAt` | date-time | yes |  |
| `sourceTime` | date-time or empty | yes | The time the device names; traps name none |
| `sourceSeq` | object | yes | The restarts of the device and its time since the last one in hundredths of a second for SNMP, the sequence and the id of the event for VES; empty for syslog |
| `repeatCount` | integer | yes |  |
| `firstReceivedAt` | date-time | yes |  |
| `truncated` | boolean | yes | A trap had more than 64 values or 32 KiB, a line more than 8,192 bytes |
| `snmp` | object or empty | yes | The trap and its values without sysUpTime and snmpTrapOID |
| `syslog` | object or empty | yes | A line of RFC 5424 or RFC 3164 |
| `ves` | object or empty | no | The VES event as the device sent it, in the ONAP Common Event Format 30.2.1 |
| `internal` | object or empty | no | What the intake says about a source itself. A second event with the same messageId and a later receivedAt holds the newer count |

## `intake.source-status.v1`

An event source fell silent, came back or is watched no longer.

| Field | Kind | Always there | |
|---|---|---|---|
| `sourceId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `elementId` | uuid or empty | yes | The network element the source belongs to |
| `state` | one of `UP`, `SILENT`, `UNKNOWN` | yes | SILENT: nothing came for three intervals. UNKNOWN: switched off, removed or without an interval |
| `since` | date-time | yes |  |
| `lastSeenAt` | date-time or empty | yes | Empty when nothing ever came |
| `lossSince` | object or empty | yes | What was lost or may be missing since the last event for SILENT, during the silence for UP; an empty count means unknown |

## `inventory.relation-changed.v1`

Two parts of the network were joined or taken apart: the whole state, the newest version counts.

| Field | Kind | Always there | |
|---|---|---|---|
| `relationId` | uuid | yes |  |
| `type` | one of `CONNECTS`, `DEPENDS_ON`, `CARRIED_BY`, `POWERED_BY` | yes |  |
| `fromId` | uuid | yes | Who needs the other one, or a cable |
| `toId` | uuid | yes |  |
| `attrs` | object | yes |  |
| `version` | integer | yes |  |
| `deleted` | boolean | yes | They are joined no longer |

## `inventory.resource-changed.v1`

A part of the network was planned, changed or removed: its whole state, the newest version counts. Seven days after the removal an empty value follows.

| Field | Kind | Always there | |
|---|---|---|---|
| `resourceId` | uuid | yes |  |
| `tenantId` | uuid | yes |  |
| `kind` | one of `REGION`, `SITE`, `RACK`, `POWER_UNIT`, `MANAGED_ELEMENT`, `CARD`, `PORT`, `INTERFACE`, `CELL`, `FIBRE`, `OPTICAL_PATH`, `TUNNEL` | yes |  |
| `role` | one of `CORE_ROUTER`, `AGG_ROUTER`, `ACCESS_ROUTER`, `GNODEB`, `OLT`, `ONT_SHELF` or empty | yes | Only a managed element has one |
| `name` | string, at most 120 characters | yes |  |
| `dn` | string | yes | The whole name with all parents, such as `Region=NR/Site=NR-S014` |
| `parentId` | uuid or empty | yes |  |
| `elementId` | uuid or empty | yes | The managed element it is a part of, or it itself |
| `siteId` | uuid or empty | yes | The site it stands in, or it itself |
| `lifecycle` | one of `planned`, `installed`, `pendingRemoval`, `removed` | yes |  |
| `vendor` | string, at most 80 characters or empty | yes |  |
| `model` | string, at most 80 characters or empty | yes |  |
| `serial` | string, at most 40 characters or empty | yes |  |
| `management` | object or empty | yes | Where its SNMP agent answers |
| `externalRefs` | array | yes | Names that other systems use for it |
| `version` | integer | yes | Rises with every change |

## `inventory.service-changed.v1`

A service or what it needs changed: the whole state, the newest version counts. An empty value means that it is gone.

| Field | Kind | Always there | |
|---|---|---|---|
| `serviceId` | uuid | yes |  |
| `code` | string | yes |  |
| `name` | string | yes |  |
| `kind` | one of `CUSTOMER`, `RESOURCE_FACING` | yes |  |
| `criticality` | one of `emergency`, `high`, `normal` | yes |  |
| `state` | one of `designed`, `active`, `suspended`, `terminated` | yes |  |
| `customerRef` | string or empty | yes | How the operator calls the customer |
| `groups` | array | yes | What it needs; of each group so many must work |
| `version` | integer | yes |  |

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
