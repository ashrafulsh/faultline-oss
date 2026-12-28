#!/usr/bin/env bash
set -euo pipefail

secrets="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/secrets.sh"
folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
export FAULTLINE_SECRETS_DIR=$folder/secrets

fingerprint() {
  (cd "$FAULTLINE_SECRETS_DIR" && sha256sum -- *)
}

mkdir "$FAULTLINE_SECRETS_DIR"
touch "$FAULTLINE_SECRETS_DIR/postgres_fault_app"
"$secrets" >/dev/null
first=$(fingerprint)
"$secrets" >/dev/null
[ "$first" = "$(fingerprint)" ] || { echo "FAIL a second run changed a secret"; exit 1; }
echo "PASS a second run changes nothing"

for name in postgres_superuser postgres_{inventory,fault,intake}_{owner,app,relay,seal} postgres_intake_{platform,registry} postgres_keycloak_owner keycloak_{admin,gateway_client,scripts_client,replay_client} kafka_{intake,inventory,fault} rabbitmq_{intake,inventory,fault,operator} redis_{gateway,inventory,operator} gateway_session_key grafana_admin; do
  length=$(wc -c <"$FAULTLINE_SECRETS_DIR/$name")
  [ "$length" -eq 48 ] || { echo "FAIL $name has $length characters, expected 48"; exit 1; }
done
[ "$(wc -c <"$FAULTLINE_SECRETS_DIR/intake_kek_1")" -eq 64 ] || { echo "FAIL the key of the vault has not 32 bytes"; exit 1; }
grep -q "does match" <<<"$(openssl x509 -in "$FAULTLINE_SECRETS_DIR/intake_syslog_certificate" -noout -checkip 10.211.7.20)" ||
  { echo "FAIL the certificate for syslog over TLS does not name the address of the devices' network"; exit 1; }
[ "$(openssl x509 -in "$FAULTLINE_SECRETS_DIR/intake_syslog_certificate" -noout -pubkey)" = "$(openssl pkey -in "$FAULTLINE_SECRETS_DIR/intake_syslog_key" -pubout)" ] ||
  { echo "FAIL the key for syslog over TLS does not belong to its certificate"; exit 1; }
[ "$(sort -u "$FAULTLINE_SECRETS_DIR"/* | wc -c)" -ge 480 ] || { echo "FAIL two passwords are the same"; exit 1; }
[ "$(stat -c %a "$FAULTLINE_SECRETS_DIR")" = 700 ] || { echo "FAIL the folder is open to others"; exit 1; }
echo "PASS passwords are long, different and in a private folder"
