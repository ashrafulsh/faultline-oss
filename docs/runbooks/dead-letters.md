# Messages were put aside

## What people see

Mostly nothing. One change or alarm is missing on a page. A service tried the message several times, could not handle it and put it aside so that the others go on.

## How to confirm it

The dashboard Messaging shows the service and the reader. Events lie in `<topic>.dlt.<reader>` for 14 days, at most 1 GiB of them, jobs in `<queue>.dlq` without an end.

```
scripts/topic.sh intake.raw-event.v1.dlt.fault-normaliser 5
scripts/queue.sh list
docker compose -p faultline-oss logs --since 1h <service> | grep 'gave up\|cannot handle'
```

The header `dlt-reason` says what was wrong.

## First action

1. Repair the cause first. Most often it is a service that is older than the sender, or an operator that the service does not know yet.
2. Send the events of that time again. Nothing is done twice, because every reader remembers what it has done:

```
scripts/replay.py intake.raw-event.v1.dlt.fault-normaliser 2027-01-16T09:00:00Z 2027-01-16T10:00:00Z
```

It takes events of the last 7 days. There is no script for jobs: ask for the same work again on its page. An import that stands still for 15 minutes says so on the page Import; import the same file again, rows that are written stay as they are. Then empty the queue; this removes every job in it for good:

```
docker compose -p faultline-oss exec rabbitmq rabbitmqctl purge_queue --vhost faultline <queue>.dlq
```

## How to know it is over

The replay says how many it has sent, and the dead letter topic gains no new ones. The alert goes away an hour after the last event. For jobs `scripts/queue.sh list` shows an empty `<queue>.dlq`.

## Whom to tell

The operator whose message it was, if it cannot be sent again. The header `tenant_id` names it.
