# A reader falls behind

## What people see

New alarms show up late, or changes of an operator arrive late. Nothing is lost as long as the reader catches up within 3 days; after that, or when they fill 1 GiB in a partition, Kafka removes the raw events.

## How to confirm it

The dashboard Messaging, *Events not read yet*, shows the service and the topic. The alert fires at more than 1,000 events for five minutes. Compare with *Requests per second* and with the runtime dashboard: a full processor, waiting threads and long garbage collection are reasons to be slow.

```
docker compose -p faultline-oss logs --since 15m <service> | grep 'waits for the database\|cannot handle'
```

## First action

- The line rises and the log says `waits for the database`: repair the database, see [api-errors](api-errors.md).
- The log says `cannot handle` for the same place again and again: the reader gives up on that one event after its repeats and goes on, see [dead-letters](dead-letters.md).
- The line falls: it is catching up after a burst. Do nothing.
- The service does not answer: `docker compose -p faultline-oss restart <service>`. It goes on where it stopped.

## How to know it is over

The line is back near 0 for five minutes.

## Whom to tell

The people in the control room while alarms are late, with the age of the oldest event.
