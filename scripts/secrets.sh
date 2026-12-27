#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

names=(postgres_superuser postgres_{inventory,fault,intake}_{owner,app,relay,seal} postgres_intake_{platform,registry} postgres_keycloak_owner keycloak_{admin,gateway_client,scripts_client,replay_client} kafka_{intake,inventory,fault} rabbitmq_{intake,inventory,fault,operator} redis_{gateway,inventory,operator} gateway_session_key grafana_admin snmp_{poller,trap}_{auth,privacy} simnet_token)

mkdir -p "$secrets_dir"
chmod 700 "$secrets_dir"
for name in "${names[@]}"; do
  [ -s "$secrets_dir/$name" ] || openssl rand -hex 24 | tr -d '\n' >"$secrets_dir/$name"
  chmod 644 "$secrets_dir/$name"
done
[ -s "$secrets_dir/intake_kek_1" ] || openssl rand -hex 32 | tr -d '\n' >"$secrets_dir/intake_kek_1"
chmod 644 "$secrets_dir/intake_kek_1"
echo "secrets are ready"
