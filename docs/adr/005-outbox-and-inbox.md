# ADR-005: A change and its message share one transaction, and a reader does its work once

Status: accepted, 2026-12-24

## Context

A service changes a row and other services have to hear of it. A message sent before the commit may tell of a change that never happened; one sent after it may never be sent. Kafka hands a record out again whenever a reader dies before it says how far it came.

## Decision

**Writing.** The service puts the message into `outbox_event` in the transaction of the change. A relay in the same service reads waiting rows in the order of their number, at most 500 or 8 MiB at a time, sends them in one Kafka transaction and marks them with one statement. The relay has a login of its own that may read and mark this one table and nothing else. A lock of its database session lets one instance send at a time; it frees itself when the instance dies.

**Order.** For one key a lower number is always committed first, because a writer locks the row the key stands for before it adds the message. When Kafka refuses a message, that message and the later ones of its key wait, 5 seconds at first and up to 60, and all others go on.

**Reading.** A reader takes a whole poll, notes the ids of its messages in `inbox_message` and does its work in the same transaction. An id that is there already is skipped. When the work fails, the poll is done again one by one. A message that fails four times, or once with a value the database will never take, goes to the dead letter topic of its reader, and the next one is handled. A record too large for its dead letter is kept there without its value, marked `dlt-value-too-large`. While the database is away nothing counts as a try.

**Tenant.** The header names the operator. It has to be known and has to be the one in the key, otherwise the record is a dead letter with the reason `bad-tenant`.

**Jobs.** Work for exactly one reader goes through RabbitMQ (`rmq:<queue>` in the outbox) with a relay loop of its own, so one broker that is away does not hold back the other. A job that fails is given back and comes again after 5 seconds to 5 minutes; after the ninth delivery it lies in `<queue>.dlq`. There is no order between jobs.

**Again.** Records in a dead letter topic can be sent to their topic once more with the same `message_id` and the same operator (`scripts/replay.py`). The owner of the topic does it, because only the owner may write there. Every reader of the topic sees them again, and the inbox drops what was done. The inbox forgets after 8 days, so messages older than 7 days are left out. Topics that keep only the newest state of a key are refused.

The promise is **at least once, in order per key**. It is never exactly once: what looks like it is the inbox at work.

## Rejected

- **Change data capture** (Debezium): a further system with its own memory and its own failures, for a rate the relay handles.
- **A lock row that is renewed** (ShedLock) for the relay: a write every few seconds, and after a crash nobody sends until it runs out.
- **Sending without a transaction of Kafka**: when the second of three messages of a key is refused, the third could overtake it.

## Consequences

- When Kafka is away, changes go on and the outbox grows. `faultline_outbox_lag_seconds` shows for how long.
- While a topic is missing, its messages are read past at every round. That is quick for thousands and slow for millions, so a missing topic has to be made, not lived with.
- When a relay or a reader has stopped for good, readiness says so.
- A relay that dies after sending and before marking sends again. The inbox drops the copies.
- Readers set `isolation.level=read_committed`, otherwise they see messages of a batch that was given up.
- Sent rows stay 24 hours and inbox rows 8 days, one day longer than the longest topic keeps its records. Topics close a segment every day, because Kafka deletes whole segments only.
- Records on `intake.raw-event.v1` from before this change carry no headers and end as dead letters.
