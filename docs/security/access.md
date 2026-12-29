# Access

Who may see which rows, and how the product makes sure.

## One database, many operators
Each network operator is a tenant. Its rows stand in the same tables as those of the others, and Postgres decides which rows a statement may touch.

- Every table with a `tenant_id` column has row level security, forced, with one policy: the row's tenant must be the tenant of the transaction. The migration calls `platform.apply_tenant_policy('<table>')`.
- `TenantTransactionManager` tells Postgres the tenant when a transaction begins, and Postgres forgets it when the transaction ends. A pooled connection never carries the tenant of the last user.
- Without a tenant a statement sees no row and can write none. This is also what happens to a statement outside a transaction, so every class that uses the database is `@Transactional`; a test of the architecture refuses one that is not.
- A transaction keeps the tenant it began with. `TenantContext` refuses to name another one until it ends.
- The login of a service owns no table and cannot pass by the policies.

## A new table
1. Give it `tenant_id uuid not null` and call `platform.apply_tenant_policy` in the same migration.
2. Start indexes with `tenant_id`.
3. Write a row of it in `TenantIsolationIT` of the service. The test finds the tables in the catalogue of the database: a table without a row, without the policy or with a second way in fails.

A service that finds an open table does not start and names it. Open means: no forced policy, a second policy for this login, a view with the rights of its owner, or a materialized view that this login may read. A service whose own login passes by the policies does not start either. Tables that are open on purpose stand in `contracts/rls-exceptions.txt` with the reason. Shared migrations stand in `platform/src/main/resources/db/platform` and share the numbers of the service: 1.1, 3 and 4. A service starts its own tables at 5.

Partitions have no policy of their own; they are safe because nobody but the owner has a right on them, and the start checks that too.

## Where the tenant comes from
| Entry | Tenant |
|---|---|
| Record from Kafka | the header `tenant_id`. It must stand in `tenant_ref` and at the start of the key; otherwise the record goes to the dead letter topic with the reason `bad-tenant` |
| Page and API | the claim `tenant_id` of the token |

The relay that sends messages works for all tenants, so it has a login of its own (`<service>_relay`). It may read `outbox_event` and write the time of sending there, and nothing else. The login that seals audit entries (`<service>_seal`) is of the same kind: [Audit](audit.md). `intake_platform` may read `engine_owner` for all tenants, because a platform administrator has to find out who holds an engine ID, and may read and empty the quarantine, which belongs to no tenant. It also writes the counts of each minute (`intake_account_minute`) for all tenants in one statement; the login of the requests can only read those of its own tenant. The same holds for the records of lost messages (`loss_record`). To write one for each operator after a restart it may read which tenants there are (`tenant_ref`), and it keeps the starts of the service and the place in the spool (`intake_run`, `spool_position`), which name no tenant. `intake_registry` may read the event sources, logins, keys and address ranges of all tenants and write nothing: the listener has to know every device before it can say whose message it is. The logins and keys it reads are encrypted.

`tenant_ref` is the list of tenants that each service keeps for itself.

## Operators and their settings
The service `inventory` owns the list of operators. A platform administrator adds, suspends and opens them on the page Operators; the first start fills the list from `platform/src/main/resources/tenants.yaml`.

- Each change goes out as `inventory.tenant-changed.v1`. Every service writes it into its `tenant_ref`, and a record with an older version changes nothing. `inventory` itself, and with it every new sign-in through the gateway, refuses a suspended operator at once; the other services do so when the record has reached them, which waits while Kafka is away. What the devices of a suspended operator send is still stored.
- A service with an empty database knows the operators of `tenants.yaml` as active until it has read this topic.
- After restoring the database of `inventory` alone, its versions can be lower than those of the other services. They keep the newer state and log a warning; raise `tenant.version` above theirs.
- This record is the only one that may name an operator the service does not know yet.
- The first administrator of a new operator is made on the computer that runs the stack: `scripts/people.py admin <short name>`.
- The table `tenant` of `inventory` has no row level security, because it is the list of all. It has no `tenant_id` column, so the check at the start does not look at it, and it does not stand in `contracts/rls-exceptions.txt`. Only endpoints for `tenant:manage` read other rows than the caller's own; the endpoints for the own operator and its settings take the id from the token and from nowhere else.
- What an operator may set is a closed list, `contracts/tenant-settings.yaml`, with type, limits and default. Anything else is refused with 422.
- To act for the operator it changes, `inventory` uses `TenantSwitch`. A test of the architecture refuses it in every other service.

`00000000-0000-0000-0000-000000000000` stands for the platform itself. It is the tenant of every request of a platform administrator, and of the audit entries of such a request, and is refused in every record of Kafka and RabbitMQ.

## A request that comes twice
- A `POST` under `/api` that changes something needs an `Idempotency-Key` of 8 to 64 letters, digits, `-` or `_`. The change and its answer are stored in one transaction. The same request with the same key gets the same answer for 24 hours, with `Idempotency-Replayed: true`; another request with that key gets 422, and one that is still running 409.
- Keys belong to one person of one operator, so nobody can fetch the answer of somebody else. The table keeps a hash of the request and the text of the answer: an endpoint must not answer with a secret.
- `PUT`, `PATCH` and `DELETE` need `If-Match` with the `ETag` that was read last. Without it the answer is 428, and 412 when somebody else changed the thing meanwhile.

## The logins of the services on Kafka
`contracts/topics.yaml` lists every topic with its owner, its settings and the groups that read it. `scripts/up.sh` runs the setup in `tools/brokers`, which makes the topics, one login per service (SCRAM-SHA-512) and the rules from that file. It can run again at any time: it repairs settings and takes away rules that are not in the file and logins that have no password in `secrets/`. It refuses to change the number of partitions, because that would mix up the order of the keys.

- Only the owner of a topic may write to it. That is why a reader may trust the operator named in a record.
- A service reads a topic only with its own groups, and writes only to the dead letters of these groups. It cannot make topics or rules.
- Nothing is allowed without a rule, and the two addresses that other containers and this computer can reach ask for a login.
- Kafka also listens on `127.0.0.1` inside its own container, without a login and with all rights. Whoever may run commands in that container owns the broker; the setup and `scripts/topic.sh` use this way.
- Passwords travel as SCRAM, never in clear, but the records themselves are not encrypted between the containers.

A new topic: add it to the file, start again with `scripts/up.sh`, and give it a schema in `contracts/events`.

### Sending dead letters again
`scripts/replay.py <dead letter topic> <from> <to> [--limit <n>] [--tenant <id>]` asks the owner of the topic, which alone may read these dead letters and write to the topic.

- The endpoint is `/internal/v1/dead-letters/replay` (`contracts/openapi/internal.yaml`). It takes only a token made for `faultline-internal` with the role `platform_admin`. A token of a person is made for `faultline-api` and gives 401.
- The gateway passes nothing on to `/internal/**`, and no service publishes its port. The script calls it from inside the container of the service.
- The login `faultline-replay` of Keycloak gets such a token and has no other right.
- Records that name no operator, and messages older than 7 days, are skipped and counted: readers forget after 8 days what they have done.
- Topics that keep the newest state of each key are refused with 409, because an old state would replace a newer one. Their owner has to send the state again.
- A reader writes its own dead letters, and the owner sends them on as its own records. Look at them with `scripts/topic.sh` first when that service may have been broken into.
- An installation made before this login existed needs it added in the console of Keycloak.

## The logins of the services on RabbitMQ
`contracts/queues.yaml` lists every queue with the services that put jobs into it and the one that works on them. `scripts/up.sh` makes `secrets/rabbitmq_definitions` from it (queues, logins as hashes, rights), and RabbitMQ loads that file when it starts.

- Each queue has an exchange of the same name. A service may write to the exchanges of its queues and read its own queues. The exchange without a name, which reaches every queue, is closed to all.
- No service may make or change a queue.
- `intake` has a login but does not get its password yet, because it sends no jobs.
- A job that fails is given back and comes again after 5 seconds to 5 minutes. After the first delivery and 8 repeats it lies in `<queue>.dlq`. While that queue cannot take it, RabbitMQ keeps it and tries again every 3 minutes. A job without its right operator goes there at once.
- The login `operator` (password in `secrets/rabbitmq_operator`) may look at the numbers on http://localhost:21113 and nothing else. `scripts/queue.sh list` shows the same without a login.
- Loading the file adds and changes, it does not remove: a queue or a login taken out of the list stays until it is deleted by hand.

## The logins of the services on Redis
`deploy/compose/redis/start.sh` makes a login for each service that uses Redis, each with its own keys. The gateway reaches `fl:sess:*` and `fl:rl:*`, `inventory` reaches `fl:<tenant>:inv:*`. Nobody may list keys, empty the store or read its settings.

## The network of the devices
The networks `devices` and `devices-ostrel` are internal: a container in them reaches the two syslog ports, the trap port and the VES port of `intake` and nothing else. Without that, Docker would let it reach every port that another container publishes on this computer.

The HTTP port of `intake` listens on its address in the network of the services (10.211.6.20) and on no address of the devices. A container in the network of the devices that has the right to change its own routes could still send to that address through `intake`. It would meet the same check of the token as everybody else; the containers of the simulator do not have that right.

Two device ports are also published: syslog over TLS on 127.0.0.1:21132 and VES on 127.0.0.1:21102. Their devices are known by a certificate or a password, so the address that Docker replaces does not matter. The VES port serves its two paths and nothing else, and looks at a body only after the password was right. Behind the published port all callers have the address of Docker, so there five wrong passwords make the real device wait too.

## People and roles
Keycloak keeps the logins in the realm `faultline` (`deploy/compose/keycloak/realm.json`). A person belongs to one tenant and has one role; platform administrators have no tenant.

- `scripts/up.sh` makes one invented login per role. `scripts/passwords.sh` prints them with the current one-time code, on a terminal only.
- `noc_supervisor`, `network_engineer`, `tenant_admin` and `platform_admin` must give a one-time code.
- Five wrong passwords lock a login for 5 minutes.
- An access token lives 5 minutes. A refresh token works once.
- After a change of a role end the sessions of that person in Keycloak: an open session is not asked for a code again. The gateway notices an ended session when it renews the token, within 5 minutes.
- Keycloak reads `realm.json` only when the realm does not exist yet. A later change of the file needs the same change in its console.

## The session of a browser
The gateway holds the tokens, the browser only a cookie: [ADR-008](../adr/008-session-in-the-gateway.md).

- `FLSESSION` is closed to scripts, sent over HTTPS or `localhost` only, and gets a new value at sign-in.
- The tokens stand encrypted in Redis. `scripts/redis.sh` looks inside with a login that can only read. The cookie carries a seal of the gateway, so the name of a stored session is not enough to use it.
- A new sign-in from our own pages ends the login before it, here and in Keycloak.
- A request that changes something needs the header `X-CSRF-Token` with the value from `GET /api/session`. Otherwise 403 `csrf`.
- The way back after sign-in is a path of this site; anything else leads to `/`.
- One address may begin 10 sign-ins a minute; more end on a page that says so. Behind a proxy or Docker many people share one address. One session may send 20 requests a second, 60 at once; more get 429 with `Retry-After`.
- A program sends `Authorization: Bearer ...` and no cookie. Both together are refused.

## Who may do what
`contracts/permissions.yaml` is the only place that says it. `scripts/permissions.py` writes `Permission.java` and `permissions.ts` from it, and the check fails when they differ.

| Scope | Meaning |
|---|---|
| `tenant` | everything of the own tenant |
| `own` | only what is assigned to this person |
| `four-eyes` | not what this person asked for |
| `platform` | on platform pages, without the data of a tenant |

`platform` holds the check for the services. Every endpoint of a controller carries `@RequiresPermission(...)` or `@SignedInIsEnough`; a service with one that has neither does not start, and any other kind of endpoint is refused when it is called. `own` and `four-eyes` open an endpoint only when it says `narrowed = true`, and then its code has to look at the person. `@PlatformEndpoint` is for platform administrators alone; with `alsoTenants = true` the roles of an operator may call it too, each for its own rows.

## What a service checks
1. Signature, issuer, audience `faultline-api` and time, with 30 seconds for clocks that differ. Otherwise 401.
2. The tenant of the token is known and active. Otherwise 403 `tenant-unknown` or `tenant-suspended`.
3. The role has the permission. Otherwise 403 that names the permission.

A key the service does not know makes it load the keys again, at most twice in 30 seconds. When Keycloak is away the known keys stay good for an hour; without any key the answer is 503, not 401.
