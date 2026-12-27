# A change of a device login never ended

## What people see

Nothing is broken. A login got a new user and new passphrases more than 14 days ago, and the old ones still work. If they were changed because somebody else knows them, that person can still send events.

## How to confirm it

```
docker compose -p faultline-oss logs --since 2h intake | grep 'has two users for more than 14 days'
```

Each line names the login, the operator and up to 20 sources that were never seen with the new user. It is written once an hour.

## First action

- Sources are named: let the operator set the new user and passphrases on these devices, then wait for an event of each. The event source shows under the new user when it was last seen.
- No source is named: every device uses the new user. Let the operator end the change under **Administration, Credentials, New passphrases**. Its old user is refused from that moment.
- A named device is gone or never sends: the change can be ended all the same. Faultline asks first, because the device would be locked out.

Nothing ends by itself, so no device loses its events without a person who decided it.

## How to know it is over

`faultline_intake_rotations_overdue` is back at 0 within an hour.

## Whom to tell

The operator of the devices, and its security team when the old passphrases are known to somebody else.
