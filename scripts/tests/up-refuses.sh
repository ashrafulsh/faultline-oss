#!/usr/bin/env bash
set -euo pipefail

up="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/up.sh"
enough=20000
fake=$(mktemp -d)
listener=
trap '[ -z "$listener" ] || kill "$listener" 2>/dev/null || true; rm -rf "$fake"' EXIT
mkdir "$fake/secrets"
echo present >"$fake/secrets/postgres_superuser"
export FAULTLINE_SECRETS_DIR=$fake/secrets

expect() {
  local wanted=$1 text=$2 output status=0
  shift 2
  output=$("$up" "$@" --check-only 2>&1) || status=$?
  [ "$status" -eq "$wanted" ] || { echo "FAIL $text: exit $status, expected $wanted: $output"; exit 1; }
  grep -qF "$text" <<<"$output" || { echo "FAIL \"$text\" is missing in: $output"; exit 1; }
  echo "PASS $text"
}

expect 0 "ready to start core" core --docker-free $enough --host-free $enough
expect 1 "the Docker machine has 5311 MiB free, profile core needs 5312 MiB" core --docker-free 5311 --host-free $enough
expect 1 "this computer has 6335 MiB free, profile full needs 6336 MiB" full --docker-free $enough --host-free 6335
expect 0 "ready to start core" core --docker-free $enough --host-free 5311 --host-ok
expect 64 "usage:" none

printf '#!/bin/sh\nexit 0\n' >"$fake/docker"
chmod +x "$fake/docker"
FAULTLINE_SECRETS_DIR=$fake/none PATH=$fake:$PATH \
  expect 1 "data of an earlier start exists but its passwords are gone" core --docker-free $enough --host-free $enough

printf '#!/bin/sh\nexit 1\n' >"$fake/python3"
chmod +x "$fake/python3"
PATH=$fake:$PATH expect 1 "Python 3.10 or newer is missing" core --docker-free $enough --host-free $enough
rm "$fake/python3" "$fake/docker"

for kind in STREAM DGRAM; do
  python3 -c 'import socket, sys, time
s = socket.socket(socket.AF_INET, getattr(socket, "SOCK_" + sys.argv[1]))
s.bind(("127.0.0.1", 21199))
if sys.argv[1] == "STREAM":
    s.listen()
time.sleep(60)' $kind &
  listener=$!
  until grep -q '127.0.0.1:21199 ' < <(ss -Hltun); do sleep 0.1; done
  expect 1 "in use: 21199 (python3 $listener)" core --docker-free $enough --host-free $enough
  kill "$listener" || { echo "FAIL the other program was stopped"; exit 1; }
  wait "$listener" 2>/dev/null || true
  listener=
done
echo "PASS the program on the port is untouched"
