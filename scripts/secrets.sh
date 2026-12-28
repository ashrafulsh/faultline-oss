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
certificate=$secrets_dir/intake_syslog_certificate
if ! [ -s "$certificate" ] || ! [ -s "$secrets_dir/intake_syslog_key" ]; then
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -sha256 -days 3650 \
    -subj "/CN=intake" -addext "basicConstraints=critical,CA:false" -addext "extendedKeyUsage=serverAuth" \
    -addext "subjectAltName=DNS:intake,DNS:localhost,IP:10.211.7.20,IP:10.211.7.148,IP:127.0.0.1" \
    -keyout "$secrets_dir/intake_syslog_key" -out "$certificate" 2>/dev/null
fi
chmod 644 "$certificate" "$secrets_dir/intake_syslog_key"
echo "secrets are ready"
