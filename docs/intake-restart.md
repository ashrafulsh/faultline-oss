# Events may be missing after a restart

## What people see

A red strip on the pages of the operator: "Events between 10:02:10 and 10:02:31 may be missing. Number unknown." An alarm may be missing, or one that ended may still stand. The strip goes away an hour after the end of that time; the record is kept for 35 days, and Administration, Intake shows those of the last 24 hours.

## How to confirm it

Each start of `intake` leaves one record per active operator, from the last moment at which everything was safe to the moment the socket was open again:

```
scripts/sql.sh intake "select started_at, safe_until, gap_from, listening_at, closed_at, clean from intake_run order by started_at desc limit 5"
```

`clean` says whether the run before was stopped in order. Then nothing that had come in is lost and the gap lasts from the close of the socket to its opening. After a kill or a crash it begins earlier, because messages may have been in memory only.

The gap can be longer than the loss. It is never shorter.

## First action

- Find out why `intake` stopped, if nobody asked for it: `docker compose -p faultline-oss logs --since 1h intake | tail -50`, and `docker inspect -f '{{.State.OOMKilled}} {{.RestartCount}}' faultline-oss-intake-1`.
- Compare the alarm list of important devices with the devices themselves for that time. Traps and syslog lines over UDP do not come again.
- INFORM and VES need nothing: a device that got no answer sends again by itself.
- For a stop you plan, use `docker compose -p faultline-oss stop intake`. It reads what is in the sockets, writes everything to Kafka or the disk and then ends, in at most 40 seconds.

## How to know it is over

`intake` is healthy, new messages come in, and no further run appears in the table.

## Whom to tell

The operators, with the two times. If devices were compared by hand, say which.
