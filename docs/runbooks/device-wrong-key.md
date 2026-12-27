# Device rejected: wrong key

## What people see

No new events of one device. The alert fires when a registered device sent more than ten messages in a minute whose digest is wrong.

## How to confirm it

```
docker compose -p faultline-oss logs --since 30m intake | grep 'rejected as bad_digest'
```

The line names the source and the operator. Two causes are possible: the passphrase or protocol on the device differs from the profile in Faultline, or somebody without the passphrase pretends to be the device.

## First action

- Somebody changed the passphrase on the device or the profile: let the operator bring both to the same state. The source under **Administration, Event sources** says when the last message was rejected and why. A login in use changes under **Credentials, New passphrases**, step by step, so that no other device is locked out.
- Nobody changed anything: events of the real device still arrive in between, because each message is checked for itself. Look in the network of the operator for who sends the others.

## How to know it is over

`faultline_intake_suspect_sources` with the reason `bad_digest` is back at 0.

## Whom to tell

The operator of the device, and its security team when nobody changed anything.
