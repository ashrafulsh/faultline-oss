#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
copy=$(mktemp -d)
trap 'rm -rf "$copy"' EXIT
mkdir -p "$copy/scripts" "$copy/contracts"
cp "$root/scripts/permissions.py" "$copy/scripts/"

expect() {
  local wanted=$1 text=$2 output status=0
  shift 2
  output=$("$copy/scripts/permissions.py" "$@" 2>&1) || status=$?
  [ "$status" -eq "$wanted" ] || { echo "FAIL $text: exit $status, expected $wanted: $output"; exit 1; }
  grep -qF "$text" <<<"$output" || { echo "FAIL \"$text\" is missing in: $output"; exit 1; }
  echo "PASS $text"
}

cp "$root/contracts/permissions.yaml" "$copy/contracts/"
expect 1 "not made from permissions.yaml" --check
expect 0 "written"
expect 0 "" --check
sed -i 's/  alarm:ack: { tenant: \[noc_operator, /  alarm:ack: { tenant: [/' "$copy/contracts/permissions.yaml"
expect 1 "Permission.java, web/src/session/permissions.ts" --check
printf 'permissions:\n  alarm:ack: { tenant: [noc_operater] }\n' >"$copy/contracts/permissions.yaml"
expect 1 "permissions.yaml:2: no such role: noc_operater" --check
printf 'permissions:\n  alarm:ack: { everybody: [noc_operator] }\n' >"$copy/contracts/permissions.yaml"
expect 1 "permissions.yaml:2: not a new permission" --check
