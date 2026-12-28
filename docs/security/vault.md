# Secrets of the devices

`intake` keeps the passphrases of SNMP version 3 for each operator. This page says how they are kept and how the key that protects them is changed.

## What is kept
- Passphrases can be written and never read again: no answer, log line or audit entry has them. Changing a profile without passphrases keeps the old ones.
- Each value is encrypted with AES-256-GCM and a new random nonce, and is bound to its operator, table, column and row. A value copied to another row cannot be decrypted.
- The keys made from the passphrases, one pair for each device, are kept the same way in `engine_key`. They leave with the source, the profile or a change of the login.
- The community of version 2c is not kept at all. The table has its SHA-256 together with the address of the device. A short community can be guessed from it, so this is no more than what version 2c itself offers: trust stays `LOW`.
- The table for requests that come twice keeps a keyed fingerprint of a request, so it does not help to guess a passphrase.

## The key
The key stands in `secrets/intake_kek_1`, 64 hex digits, made by `scripts/secrets.sh`. Only the container of `intake` gets it. **Without this file the passphrases are lost**: keep a copy apart from the copy of the database.

`faultline.vault.key` in `services/intake/src/main/resources/application.yaml` names the newest key. The number stands in front of each value (`v1:`). `intake` does not start when a value needs a key that it does not have.

## Changing the key
1. Write 64 new hex digits to `secrets/intake_kek_2`: `openssl rand -hex 32`.
2. Give it to `intake` in `deploy/compose/compose.yaml` as `kek-2`, beside `kek-1`, and set `faultline.vault.key` to `2`.
3. Start `intake` again. Ten seconds later it moves all values to the new key, 100 at a time, and tries again every hour. A value that it cannot read keeps its old key and is named in the log.
4. Take `kek-1` away and start again. If a value still needs it, `intake` refuses to start and names the key: put it back.

Backups made before this still need the old key.

## The key of the ports for syslog over TLS and VES
`secrets/intake_syslog_key` and `secrets/intake_syslog_certificate` are made once by `scripts/secrets.sh`, valid for ten years. The certificate signs itself, so each device has to be told to trust it. To use one of your own authority, replace both files and start `intake` again.

## Who owns a device
- An engine ID belongs to one source of one operator, whatever the user name. Engine IDs are no secret, so somebody could register a foreign one. A platform administrator finds the holder with `GET /api/intake/v1/engine-owners?engineId=` and takes it away with `DELETE /api/intake/v1/engine-owners/{engineId}` and a reason.
- A source for INFORM gets a user name made by us. Two operators may use the same user name for their devices; for an INFORM this name alone tells them apart.
- Version 2c and SHA-1 need the setting `allowLegacySnmp` of the operator. A version 2c device also needs an address inside the ranges that a platform administrator gave to the operator (`/api/intake/v1/tenant-source-ranges/{tenantId}`). The ranges of two operators cannot overlap.
- A syslog source is a host name at an address inside those ranges. The address is compared again for each line.
- A TLS source is the common name in a certificate that a proven authority of the operator signed. The certificate of an authority is no secret and is kept as it is; its private key is refused when somebody pastes it. The proof, and why it is needed: [ADR-015](../adr/015-who-a-device-is.md).
- A VES source is a user name and a password of 256 random bits, both made by us. Only the SHA-256 of the password is stored; a slow hash would protect a word that a person chose, and this one cannot be guessed. The password is shown once.
- An engine ID that sent no signed message within 7 days after it was registered is given free again, with an entry in the audit.

## What the listener refuses
| Reason | Meaning |
|---|---|
| `unknown_engine`, `unknown_user` | Nobody registered this engine ID, or not with this user |
| `unregistered` | Version 2c with a community and address that belong together nowhere, or an address outside the ranges of the operator. For syslog: a host name that nobody registered, or no host name at all. For syslog over TLS: a certificate of a proven authority with a common name that no source has |
| `address_mismatch` | A syslog line with a host name that is registered at another address |
| `bad_digest`, `decrypt` | The keys do not fit |
| `wrong_secret` | A VES event with a known user and a wrong password |
| `not_in_window` | The clock of the message is more than 150 seconds behind, or its restart counter went backwards |
| `unsupported_level` | Not signed and encrypted |
| `malformed` | No message of SNMP, or no trap. For VES: no event of the format, or one that is too large |

Syslog over TLS refuses before there is a message. `faultline_intake_tls_refused_total` counts these connections: `handshake` (no certificate, or not one of a proven authority), `limit` (more than 100 of one operator or 200 in all) and `frame` (a length that is missing, wrong or over 8,192).

VES refuses in its answer, so the device sees the reason; nothing of it goes to the quarantine. `faultline_ves_response_total` counts the answers by their code, `faultline_ves_repeat_total` the events that came a second time.

Each refusal is counted in `faultline_intake_rejected_total`. For SNMP and syslog the first three and `address_mismatch` also go to the quarantine for 30 days: the address, the names and the first 2,048 bytes, at most 10 a minute from one address and 1,000 a minute in all. A message of version 2c is kept without its bytes, because the community stands in them in clear. A platform administrator reads the list with `GET /api/intake/v1/quarantine`.

Why it is made this way: [ADR-015](../adr/015-who-a-device-is.md) and [ADR-003](../adr/003-snmp-library.md).
