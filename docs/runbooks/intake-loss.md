# Messages of devices were lost

## What people see

An alarm may be missing, or one that ended may still stand. Faultline knows how many messages of which source were lost, and in which minute.

## How to confirm it

`faultline_intake_lost_total` rose. The records say more:

```
scripts/sql.sh intake "select minute, tenant_id, source_id, reason, count from loss_record where count is not null order by to_at desc limit 20"
```

| Reason | What it means |
|---|---|
| `SPOOL_FULL` | Kafka was away and the disk had no room left, or could not be written |
| `QUEUE_FULL` | more came in than `intake` could hand on, 64 MiB waited in memory |
| `REFUSED_BY_KAFKA` | one event was larger than Kafka takes |
| `SPOOL_CORRUPT` | a record on the disk was damaged; the ones around it were read |
| `RESTART_GAP` | `intake` was not running; the number is not known, so `count` is empty |

Each operator reads its own records under `GET /api/intake/v1/losses`. When the minute is over, an event `faultline.intake.loss` goes to `intake.raw-event.v4` for each counted record.

## First action

- `SPOOL_FULL`: bring Kafka back, then look at the room of the disk. See [spool-filling](spool-filling.md).
- `QUEUE_FULL`: look for a source that sends far more than the others.
- `SPOOL_CORRUPT`: look at the health of the disk before anything else.
- `RESTART_GAP` alone raises no alert. Find out why `intake` stopped if nobody asked for it.

What was lost over UDP does not come again. Devices that ask for an answer (INFORM, VES) got none and send the message again by themselves.

## How to know it is over

`faultline_intake_lost_total` stays the same for ten minutes.

## Whom to tell

The operators in the records, with the time and the number, so that they compare the alarm list of these devices with the devices themselves.
