# The counts of the intake do not balance

## What people see

Nothing on the pages. But Faultline can no longer say what became of every message of the devices: some that came were neither published, folded, refused nor counted as lost. Such a loss would be silent, and that is what the counts are there to prevent.

## How to confirm it

`faultline_intake_accounting_imbalance` is above 0. It adds up, over all minutes of the last day that are older than five minutes, the messages without an end.

```
scripts/sql.sh intake "select minute, source_id, received - published - folded - spooled - rejected - dropped as missing from intake_account_minute where received <> published + folded + spooled + rejected + dropped and minute < now() - interval '6 minutes' order by minute desc limit 20"
```

Each row names a source and the minute in which its messages came. Rows from around a restart of `intake` can be wrong because the last 10 seconds of counts are lost when a process is killed; they do not raise the alert.

## First action

- Look for errors of that minute: `docker compose -p faultline-oss logs --since 2h intake | grep -E '"level":"(WARN|ERROR)"'`.
- Many sources in the same minute: look at Kafka and at the memory of `intake` first.
- One source only: keep its rows and some of its messages for a bug report. It is a mistake in Faultline, not in the device.

A restart sets the number to 0 because it is kept in memory. It repairs nothing, so save the rows before.

## How to know it is over

The number stays at 0 for an hour while messages come in.

## Whom to tell

The operator of the named sources, because alarms of that minute may be missing.
