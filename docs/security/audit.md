# Audit

What people change leaves an entry, and an entry that is changed or removed after it got its seal is noticed, within the limits named below.

## What is written
A use case that changes something calls `Audit.record(...)` in its own transaction. When the entry cannot be written, the change does not happen either. An entry holds the time, the login and its network address, the action, the object, its state before and after, a reason and the trace id.

- `403` for a missing permission is written too, for every request that would change something and for reading the audit entries. The same person at the same endpoint leaves one such entry a minute. It has a transaction of its own; when it fails the request is refused all the same and the log says so.
- Changes that a service makes on its own at the first start are not entries.
- Address ranges that a platform administrator gives to an operator, and an engine ID that they take away, are entries of that operator.
- Entries belong to the operator of the person. What platform administrators do belongs to the platform, `00000000-0000-0000-0000-000000000000`.

A field marked `@Sensitive`, and every field whose name contains password, passphrase, secret, token, community, credential or a private, auth or API key, is written as `"***"`.

What a person asks to send again from the dead letters is written before it is sent, so the entry also stands when Kafka did not take it.

The trace id comes from the caller, a hint for the search and no proof.

## The chain
Every second a sealer in each service gives the new entries of each operator the next number (`seq`) and two hashes. `hash` is the SHA-256 of the hash before (64 zeros at the start) followed by the whole row as JSON with sorted keys. `audit_seal` keeps the last number and hash.

- The login of the service may add and read entries and nothing else. The login of the sealer (`<service>_seal`) may set number and hashes once and cannot change anything else.
- Numbers follow the order in which entries are sealed. The time of an entry is the clock of the service, which can jump.
- Two instances of a service can seal at the same time: the row in `audit_seal` lets one work for each operator.

## Verify
The button on the page Audit, or `POST /api/<service>/v1/audit-events/verify`, computes the chain again. It names the first number that does not fit: a changed entry itself, the entry after a removed one, or the first that is missing at the end. Entries without a seal for more than 60 seconds are an error too. After 5 seconds it answers with `next`; ask again with `{"after": <next>}`. Two requests at a time may verify or save a table in each service; more get 429.

## What verify cannot see
- An entry waits about a second for its seal, longer while the sealer is down. Until then the owner of the tables can change or remove it without a trace.
- Verify trusts the database for the last number and hash. Somebody with the password of the owner or of Postgres itself can write a whole new chain. Each service therefore writes the last number and hash of every operator to its log at the start and once an hour (`audit head of ...`). Keep these lines on another machine: an old line must still fit the entry with that number. What was sealed after the last line can be cut off unseen.
- The container of a service holds the passwords of the owner, the service and the sealer. The rights above stop a mistake or an injected statement, not somebody who has taken over the whole process.

## The page
Permission `audit:read`. An auditor and a tenant administrator see their operator, a platform administrator sees the entries of the platform and nothing of the operators. The table can be saved as CSV, at most 10,000 entries at once; a cell that begins like a formula gets an apostrophe.

## Address of a person
The gateway tells the services the address it was called from in the header `X-Faultline-Client` and overwrites whatever the caller wrote there. With Docker on one computer, or with a proxy in front, that is the address of Docker or of the proxy. The services publish no port, so only containers of the stack can reach them without the gateway.
