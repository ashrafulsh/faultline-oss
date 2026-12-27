#!/usr/bin/env bash
set -euo pipefail

run() {
  psql --no-psqlrc --quiet --set ON_ERROR_STOP=1 --username postgres --dbname "$@"
}

role() {
  run postgres --set role="$1" --set secret="/run/secrets/postgres_$1" <<'SQL'
\set password `cat :secret`
select format('create role %I', :'role')
 where not exists (select from pg_roles where rolname = :'role') \gexec
alter role :"role" login password :'password' nosuperuser nocreatedb nocreaterole nobypassrls noreplication;
SQL
}

database() {
  run postgres --set name="$1" --set owner="$2" <<'SQL'
select format('create database %I owner %I', :'name', :'owner')
 where not exists (select from pg_database where datname = :'name') \gexec
revoke all on database :"name" from public;
\connect :"name"
revoke all on schema public from public;
grant all on schema public to :"owner";
SQL
}

runtime_login() {
  run "$1" --set name="$1" --set role="$2" <<'SQL'
grant connect on database :"name" to :"role";
grant usage on schema public to :"role";
alter role :"role" set lock_timeout = '3s';
alter role :"role" set idle_in_transaction_session_timeout = '60s';
SQL
}

run postgres <<'SQL'
revoke connect, temporary on database postgres, template1 from public;
SQL

services=(inventory fault intake)
for service in "${services[@]}"; do
  role "${service}_owner"
  role "${service}_app"
  role "${service}_relay"
  role "${service}_seal"
  database "fl_$service" "${service}_owner"
  runtime_login "fl_$service" "${service}_app"
  runtime_login "fl_$service" "${service}_relay"
  runtime_login "fl_$service" "${service}_seal"
done
for login in platform registry; do
  role "intake_$login"
  runtime_login fl_intake "intake_$login"
done
role keycloak_owner
database fl_keycloak keycloak_owner
