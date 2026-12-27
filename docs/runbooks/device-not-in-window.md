# Device rejected: not in time window

## What people see

No new events of one device, while the device itself says that it sends them. The alert fires when 20 messages of one registered device were refused within five minutes because of their time.

Every message of SNMP version 3 carries how often the device has started and the seconds since then. Both may only go forward. They go backwards when the device was swapped, was set back to factory settings, or lost its counter. The same alert comes when somebody sends caught messages again.

## How to confirm it

```
docker compose -p faultline-oss logs --since 30m intake | grep 'rejected as not_in_window'
```

The line names the source and the operator. Ask the operator:

- Was the device swapped or restarted with an empty configuration? Then its counter began again.
- Is it still running untouched? Then somebody may be replaying messages. **Do not reset the clock**: look for who sends them.

## First action

After a swap, a network engineer of the operator opens the source under **Administration, Event sources**. Its state is "Clock was reset?". **Reset engine time** sets the clock back; it needs the permission `source:manage`.

The next signed message sets the new clock. Until it arrives, a message that somebody caught earlier would be accepted too, so reset only when the device is really sending. The reset is an entry in the audit of the operator.

A new device usually has a new engine ID. Then the alert does not fire, the messages stand in the quarantine as `UNKNOWN_ENGINE`, and the source needs the new engine ID.

## How to know it is over

New events of the device arrive, and `faultline_intake_suspect_sources` with the reason `not_in_window` is back at 0.

## Whom to tell

The operator: from when to when events of this device are missing. What it sent in that time was refused and is not stored.
