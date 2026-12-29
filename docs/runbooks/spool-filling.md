# Events of devices wait on the disk

## What people see

Events come late. New messages of devices are taken and stay on the disk of `intake` until Kafka takes them; none is lost while there is room. Devices that ask for an answer get it as usual.

## How to confirm it

`faultline_intake_spool_bytes` stays above 100 MiB. The spool holds at most 1 GiB, about 2 million events of 500 bytes.

```
docker compose -p faultline-oss logs --since 30m intake | grep -E 'events go to|spool'
docker compose -p faultline-oss exec intake df -h /data/spool
```

`faultline_intake_spool_lanes` counts the sources that send more than their share, 500 events in a second or 200 for VES. Each waits in a folder of its own, named after the source, and is sent at its share. Together they take at most half of the room.

"Kafka does not keep up, events go to the disk" is the beginning, "the spool is empty, events go to Kafka again" the end.

## First action

- See whether Kafka runs and has room: `docker compose -p faultline-oss ps kafka` and its log. The spool empties by itself as soon as Kafka answers, oldest event first.
- Kafka runs and the spool still grows: devices send more than their share. Everybody else is not delayed. Look at which source sends most: `scripts/sql.sh intake "select source_id, sum(received) from intake_account_minute where minute > now() - interval '10 minutes' group by 1 order by 2 desc limit 10"`.
- Never delete files under `/data/spool`: each holds events nobody else has. A restart of `intake` is safe, reading goes on where it stopped.

## How to know it is over

The number falls to 0 and stays there. `scripts/spool.sh drain` waits for it and says when the spool is empty; do that before you install a version of Faultline that has no spool.

## Whom to tell

Nobody while it falls. If it nears 1 GiB, tell the operators that new messages will be lost: [intake-loss](intake-loss.md).
