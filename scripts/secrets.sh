#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

names=(postgres_superuser postgres_fault_{owner,app,relay} postgres_keycloak_owner keycloak_{admin,gateway_client,scripts_client,replay_client} kafka_{intake,fault} rabbitmq_{intake,fault,operator} redis_{gateway,operator} gateway_session_key)

mkdir -p "$secrets_dir"
chmod 700 "$secrets_dir"
for name in "${names[@]}"; do
  [ -s "$secrets_dir/$name" ] || openssl rand -hex 24 | tr -d '\n' >"$secrets_dir/$name"
  chmod 644 "$secrets_dir/$name"
done
echo "secrets are ready"
