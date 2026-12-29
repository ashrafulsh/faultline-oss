# ADR-003: SNMP4J for the protocol, our own rules around it

Status: accepted, 2026-12-27

## Context

`intake` has to receive traps of SNMP version 3 from many operators through one port. Writing the protocol and its cryptography ourselves would be a mistake. The Java library SNMP4J 3.13.2 (Apache 2.0) has them, but it is made for one administrator who trusts everybody in its list of users.

## Decision

SNMP4J reads the messages, checks the digest and decrypts. Its parts are put together by hand, and these rules are ours:

- **Only registered engines.** The library can learn new engine IDs from messages. That is switched off, or strangers would fill its table.
- **Only signed and encrypted messages.** The library also accepts a message without a digest that names a known user. We refuse it, with the reason `unsupported_level`.
- **An old message stays old.** The library compares the time of a message only with the newest one it has seen. After a silence of a day, the last message that somebody caught on the wire would count again. We also compare with the running clock: more than 150 seconds behind it means `not_in_window`. This holds for every message up to the newest one that arrived. A newer one that was lost or held back on the way still counts when it comes late, as RFC 3414 has it: the receiver cannot tell it from a device with a slow clock.
- **A clock that survives a restart.** The clock of each device is stored every ten seconds and at the end, so a restart does not open the door to old messages.
- **Stored keys.** Making the two keys of one device means hashing 2 MiB. The keys are made once and kept encrypted.
- **An engine of our own that counts its starts.** An INFORM is signed for our engine ID, so our clock decides whether it is new. Our engine ID and its restart counter are stored, and the counter goes up before the socket opens. A device notices the new number, asks for our clock and goes on. An INFORM that somebody caught before the restart is refused.
- **An answer only when the event is safe.** The answer to an INFORM goes out after Kafka has confirmed the event. Without it the device sends again, so an event can arrive twice but not get lost. The requests that wait for this may take 32 MiB of memory together; above that, new ones get no answer.
- **Devices that count alike.** The library remembers an open request by the two numbers that the device chose. Two devices that both begin at 1 would lose one answer. We take the request out of that memory at once and put it back for the moment in which its answer is made.
- **Copies inside the 150 seconds are not refused.** The protocol cannot tell them from a device that sends twice. They are counted as repeats of one alarm later on.

## Rejected

- **`snmptrapd` of net-snmp as a second process**: one configuration file for all operators, no reason for a refusal that we can count, and a restart for each new device.
- **A protocol of our own**: the parsers of others have had twenty years of broken messages.

## Consequences

- One thread receives, one checks. Between them the senders take turns, so a device that floods delays only itself. A message that waits stands in the 4 MiB of the socket or in 16 MiB of memory. How many it can take is measured with the load tests.
- A device whose restart counter goes backwards, for example after a swap, is refused until somebody resets its clock: [runbook](../runbooks/device-not-in-window.md).
- An update of the library has to pass the tests with net-snmp in `TrapsIT`.
