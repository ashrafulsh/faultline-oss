# A certificate for syslog over TLS ends soon

## What people see

Nothing is broken yet. When the certificate ends, the devices that depend on it are disconnected and their syslog lines are lost until somebody acts.

## How to confirm it

```
docker compose -p faultline-oss logs --since 2h intake | grep 'ends at'
```

The label `kind` of `faultline_intake_certificates_ending` says whose certificate it is:

| `kind` | Whose | The log line names |
|---|---|---|
| `authority` | the authority of an operator | the authority and the operator |
| `device` | a device that is connected now, or an authority between it and yours | the operator and the serial number of the certificate |
| `server` | the port of Faultline itself | the end |

A device that is not connected is not counted.

## First action

- `authority`: the operator removes it under **Event sources, Certificate authorities**, adds the renewed one, proves it and chooses it in the event sources that used the old one. Do it in a quiet hour: the devices are disconnected in between. When the renewed authority has a new key, add it first, move the sources one by one and remove the old one last; nothing is interrupted then.
- `device`: the operator puts a new certificate with the same common name on the device. The source stays as it is.
- `server`: put a new certificate and key into `secrets/intake_syslog_certificate` and `secrets/intake_syslog_key`, start `intake` again, and give the new certificate to every device that trusts the old one.

## How to know it is over

`faultline_intake_certificates_ending` is back at 0: for a device within 10 seconds after it connected with the new one, for the others within an hour.

## Whom to tell

The operator of the devices. For the certificate of Faultline, every operator whose devices use syslog over TLS.
