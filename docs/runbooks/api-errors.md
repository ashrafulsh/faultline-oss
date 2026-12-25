# Requests fail

## What people see

Pages say that something went wrong, or that a part of Faultline does not answer. The alert names the service. It fires when so many requests fail that the goal of 99.9 percent in 28 days is lost early: more than 1.44 percent in an hour, or more than 0.6 percent in six hours, and at least five of them.

## How to confirm it

Open the dashboard Overview and choose the service. *Failed requests* shows since when, *Slowest routes* shows whether it was slow before. The first failures after a restart can be missing there, the log has them all. Then read its errors:

```
docker compose -p faultline-oss logs --since 30m <service> | grep '"level":"ERROR"\|"status":5'
```

Every line has a `traceId`. Put it into Grafana, Explore, Tempo: the trace shows which service or statement failed. Traces with an error are always kept.

## First action

- The database is away (`the database cannot be reached`): `docker compose -p faultline-oss ps postgres`, then its log. The services connect again by themselves.
- One service is not healthy: `docker compose -p faultline-oss restart <service>`. Requests that were under way are lost, messages are not.
- It began with a new version: go back to the version before. Tables only gain columns, so the older version can read them.

## How to know it is over

*Failed requests* is back at 0 and stays there for ten minutes. The alert itself looks at a whole hour and goes away later.

## Whom to tell

The operators whose people use the service, if it took longer than 15 minutes: from when to when, and which pages.
