# ADR-016: No message is lost in silence

Status: accepted, 2026-12-29

## Context

Most devices report over UDP: they send once and never ask whether it arrived. Kafka can be away, a device can flood, the computer can be too slow, a process can be killed. Some messages will be lost. An operator who does not know that trusts an alarm list that is wrong.

## Decision

**Each message has one beginning and one end.** It is counted when it comes, and then as published, folded, refused, waiting on the disk or lost, per source and minute. The sums have to balance. A gauge adds up what has no end, and an alert fires when it is not 0.

**Equal messages in a row become one event with a number.** This begins above 50 messages in a second from one source, and only for neighbours that say the same. Raise, clear, raise never changes its order.

**The disk takes over when Kafka does not.** After 2 seconds without an answer, events go to files of 64 MiB with a checksum for each record, 1 GiB in all. INFORM and VES are answered as soon as the event is synced, because then it survives. Everything goes to Kafka again in the old order; new events wait behind the old ones. Before the change to the disk the producer is closed, not flushed, so that no record it still holds can overtake.

**The position is stored together with the counts.** Both go into one transaction. After a crash the events since then are sent again with the same id, and counted again, because their counts were lost too.

**A device that floods delays itself.** A source has 500 events in a second and a burst of 5,000, a VES sender 200. What is above waits on the disk in a lane of its own, at most 32 of them and at most half of the room together. All unknown senders share 100 messages in a second. Before a datagram is looked into, the senders take turns in memory, and one address fills at most half of what is free.

**An unknown number is said as unknown.** What the system drops is read from `/proc/net/udp`; the number is known, but not whose messages they were, so every operator is told. After a restart nobody can count what was on its way. So a time is stored every 10 seconds up to which everything is safe, and the start writes one record from that time to the opening of the socket. It can be longer than what was lost, never shorter.

**Silence is reported, not guessed.** A source with an expected interval is silent after three of them, and back with its first message. A source without an interval is shown as unknown.

## Rejected

- **Write every event to the disk first**: safe, but each message pays for an outage that is rare.
- **Send everything twice instead of keeping a position**: the reader removes duplicates, but a day of them after each restart hides real load.
- **Drop what is above the share**: simple, and it loses the storm that an operator most needs to see.
- **Raise the buffer of the producer instead of a spool**: memory ends within seconds in a storm, and a killed process loses it.

## Consequences

- One event can come twice with the same `messageId`; every reader has to take it once.
- The spool holds events nobody else has. Before a version without it is installed, `scripts/spool.sh drain` has to say that it is empty.
- `intake` starts only where `/proc/net/udp` can be read: on Linux or in a Linux container.
- Two damaged neighbours in the spool whose headers are both destroyed count as one.
- A second `intake` needs a spool of its own.
