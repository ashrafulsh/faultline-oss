# ADR-008: The gateway keeps the login, the browser keeps a cookie

Status: accepted, 2026-12-24

## Context

People sign in with Keycloak. Something has to hold the tokens Keycloak gives out, and a script that finds its way into a page can read everything the page can read.

## Decision

The gateway signs people in (authorization code with PKCE) and keeps their tokens in Redis, encrypted. The browser gets the cookie `FLSESSION`, which scripts cannot read. For each request the gateway looks the session up, renews the access token shortly before it ends, and passes the token to the service behind it. Every request that changes something needs a second token that only our own pages know.

A session ends after 30 minutes without a request, after 8 hours in any case, at sign-out, or when Keycloak no longer renews its token.

## Rejected

- **Tokens in the browser**: any script of the page could take them away and use them elsewhere.
- **Session in the memory of the gateway**: a restart signs everybody out, and a second gateway would not know the people of the first.
- **A message from Keycloak when a login ends**: one more open entry. An access token lives 5 minutes, so an ended login stops within that time.

## Consequences

- Without Redis nobody can sign in, and people who are signed in get an answer that says so. The services go on collecting.
- Programs do not use the cookie: they send their own token and get no session.
- A request with a cookie and a token at once is refused.
- A refresh token works once. When Keycloak renews it but the answer is lost, the person has to sign in again.
- A page that keeps asking for new data keeps its session alive until the 8 hours are over.
