# Messages are not sent

## What people see

What was changed on one page does not arrive on others: a new operator is missing in the fault service, a suspended one still works there. Nothing is lost; the messages wait in the table `outbox_event` of the service.

## How to confirm it

The dashboard Messaging shows the age of the oldest message for each service and broker, `kafka` or `rabbitmq`. The alert fires when it is older than 60 seconds, or when the service has not been able to read its messages for so long. Look at the broker it names:

```
docker compose -p faultline-oss ps kafka rabbitmq
docker compose -p faultline-oss logs --since 15m <service> | grep 'the relay for\|did not take\|RabbitMQ is away\|refuses jobs'
scripts/queue.sh list
```

## First action

- The broker is stopped or not healthy: `docker compose -p faultline-oss start <broker>` and read its log. The most common cause is a full disk.
- Kafka is healthy but refuses: the log of the service says why. A refused login means that the files in `secrets/` and the users of the broker no longer fit.
- RabbitMQ is healthy but takes nothing: it stops all senders when memory or disk is short; `docker compose -p faultline-oss exec rabbitmq rabbitmqctl status` lists the alarm.

Never delete rows of `outbox_event`. A row that is gone is a change that the other services never learn of.

## How to know it is over

The line falls to 0. Everything that waited is sent in its old order; what arrives twice is dropped by the reader.

## Whom to tell

Nobody, if it took a few minutes. After more than an hour the operators, because alarms and settings were old in that time.
