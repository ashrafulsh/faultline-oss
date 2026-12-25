# The audit chain is not whole

## What people see

Nothing on the normal pages. The page Audit says that the chain does not fit from an entry on, or that new entries have no seal yet.

## How to confirm it

Read which of the two it is on the dashboard Messaging. The line also rises when the service cannot ask the database. *Oldest audit entry without a seal* above 60 seconds means that sealing stands still. If it is near 0, somebody has pressed *Verify* and the chain did not fit:

```
docker compose -p faultline-oss logs --since 2h <service> | grep '"event":"audit.broken"\|wait for their seal\|audit head'
```

## First action

**Sealing stands still:** the database login `<service>_seal` cannot connect or the database is away. Repair that; the entries are sealed afterwards in their order.

**The chain does not fit:** treat it as an attack until you know better.

1. Change nothing in the database, and do not restart anything.
2. Save a copy: `docker compose -p faultline-oss exec -T postgres pg_dump -U postgres -Fc fl_<service> > evidence.dump`.
3. Save the log of the service. Once an hour it holds the newest number and hash of every chain. The log only goes back 30 MB; if you keep these lines on another machine, take them from there. The last hour whose hash still fits says how far the entries can be trusted.
4. Change the passwords in `secrets/` that open the database.

## How to know it is over

Sealing: the line is back near 0. A broken chain stays broken; that is its purpose. The alert goes away an hour after the last check, the finding does not.

## Whom to tell

For a broken chain at once: the person responsible for security, and the operator whose chain it is, with the number of the first entry that does not fit.
