# Connect a device

Faultline takes events only from devices that somebody registered. The page is **Event sources**; network engineers and tenant administrators may use it. Everything else that arrives is kept apart in the quarantine for 30 days, where a platform administrator can look at it.

| The device sends | Port on `intake` | How it is known |
|---|---|---|
| SNMP version 3 traps | 1162/udp | its engine ID and a signed login |
| SNMP version 3 informs | 1162/udp | a user name that Faultline makes, and a signed login |
| SNMP version 2c traps | 1162/udp | community and address, only when the operator allows it |
| Syslog over UDP | 5514/udp | the host name in the line and the address it came from |
| Syslog over TLS | 6514/tcp | its certificate, signed by an authority that the operator has proven |
| VES events | 21102/tcp, HTTPS | a user name and a password that Faultline makes |

Who owns an engine ID and what is refused: [the vault and the listener](security/vault.md). Why an address alone is never enough: [ADR-015](adr/015-who-a-device-is.md).

## Syslog over UDP

1. A platform administrator gives the operator its address ranges once, with `PUT /api/intake/v1/tenant-source-ranges/{tenantId}`.
2. Add an event source of the kind **Syslog** with the host name exactly as the device writes it, capital letters aside, and the address it sends from.
3. Choose the time zone of the device if it writes the old format.
4. Point the device to `intake`, port 5514/udp, press **Test** and let it send a line.

Both formats are read, RFC 5424 and the older RFC 3164. The old one names neither year nor zone: Faultline takes the zone of the source and the year that puts the line nearest to the time it arrived. A line without a usable priority, or with a head that cannot be read in full, is kept with the mark `PARTIAL`, and nothing of it is lost. A line without a readable host name cannot be tied to a device and goes to the quarantine.

A line has room for 8,192 bytes; what is longer is cut and marked.

## Syslog over TLS

The better way for a device that can do it: the line is encrypted, and nobody else can write in the name of the device. Its events count as high trust.

**Once for each authority**, by a tenant administrator:

1. Open **Event sources, Certificate authorities, Add authority**, and paste the certificate of the authority that signs your devices' certificates. Without one, make it:

   ```
   openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -days 3650 \
     -subj "/CN=Access network" -keyout authority.key -out authority.pem
   ```

2. Faultline shows a code. Within 24 hours, sign a certificate that has this code as its common name:

   ```
   openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -subj "/CN=<code>" -keyout proof.key |
     openssl x509 -req -CA authority.pem -CAkey authority.key -days 1 -out proof.pem
   ```

3. Paste `proof.pem` and press **Send proof**. Only who has the key of the authority can do this. `authority.key` stays with you; Faultline never asks for it.

**For each device**:

1. Sign a certificate with the name of the device, and put `device.pem` and `device.key` on it:

   ```
   openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -subj "/CN=<name of the device>" -keyout device.key |
     openssl x509 -req -CA authority.pem -CAkey authority.key -days 365 -out device.pem
   ```

2. Let the device trust the certificate of Faultline, `secrets/intake_syslog_certificate`. It is valid for the names `intake` and `localhost` and for the addresses of `intake` in the networks of the devices.
3. Add an event source of the kind **Syslog TLS** with the authority and the common name, capital letters as they stand in the certificate.
4. Point the device to `intake`, port 6514/tcp, and press **Test**.

Faultline takes TLS 1.2 and 1.3 and the frames of RFC 5425: the length of the line, a space, the line. An operator has room for 5 authorities and 100 connections, all operators together for 200.

| This happens | What to do |
|---|---|
| The certificate of a device ends or its key is lost | Sign a new one. For a lost key also change the common name in the source, because Faultline does not read revocation lists: the old certificate is refused only when no source has its name |
| The authority is renewed with a new key | Add and prove the new one, then change the sources one by one |
| The authority is renewed with the same key | Remove the old one, add and prove the new one, then choose it in each source. One key can be proven only once |

Faultline warns 14 days before the end of a certificate: [runbook](runbooks/certificate-ending.md).

## VES events

VES is the format in which 5G radio and core equipment reports: JSON over HTTPS, in the shape that ONAP calls the Common Event Format, version 30.2.1.

1. Add an event source of the kind **VES**.
2. Press **Make password** in its details and copy the password. It is shown once; Faultline keeps only its hash. **Make new password** ends the old one at once.
3. Let the device trust the certificate of Faultline, `secrets/intake_syslog_certificate`.
4. Give the device the address, the user name and the password. The address that the page shows comes from the setting `VES_URL` of `intake`.
5. Press **Test**. Many devices send a heartbeat by themselves.

One event goes to `/eventListener/v7`, 1 to 100 events in one request to `/eventListener/v7/eventBatch`. One wrong event refuses the whole batch.

| Answer | Meaning | What the device should do |
|---|---|---|
| 202 | Stored. An event that came before, with the same event ID, sequence and time, is answered like this too. It is not stored again within 15 minutes, unless `intake` started anew or the source sent 20,000 others since | Nothing |
| 400 | Not an event of the format; the answer names the field | Do not send it again |
| 401 | Unknown user, wrong password, or the source is switched off. After 5 wrong passwords in a minute from one address this address waits; `Retry-After` says how long | Correct the login |
| 413 | More than 1 MiB, or one event with more than 900 KiB | Send less at once |
| 503 | Not stored, or of a batch not all of it, for example while Kafka is away and the disk of `intake` has no room left. What comes twice has the same message ID | Send it again after `Retry-After` |

## Nothing arrives

| The quarantine says | What to do |
|---|---|
| Its host name is registered at another address | Compare the address in the quarantine with the source. Behind NAT the address changes |
| No switched-on source has its host name and address | Compare the host name with the source, see whether the source is switched off, or see whether the address still lies in the ranges of the operator |
| No switched-on source has the name in its certificate | Compare the common name with the source, capital letters too, and see whether the source is switched off |
| Nothing at all | The line did not reach `intake`: look at the route, the port and the firewall. While unknown senders together send more than 100 messages in a second, the rest of theirs is only counted. With TLS the certificate may be refused: it has to be valid now, signed by a proven authority, with one common name, an RSA key of at least 2,048 bits or a curve of at least 256, and no SHA-1 |

The operator does not see the quarantine, and a wrong address is not shown at the source: ask the platform administrator.
