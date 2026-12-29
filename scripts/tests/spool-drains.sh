#!/usr/bin/env bash
set -euo pipefail

spool="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/spool.sh"
fake=$(mktemp -d)
trap 'rm -rf "$fake"' EXIT
cat >"$fake/docker" <<'DOCKER'
#!/usr/bin/env bash
[ -s "$ANSWERS" ] || exit 1
head -n 1 "$ANSWERS" | tr , '\n'
[ "$(wc -l <"$ANSWERS")" -eq 1 ] || sed -i 1d "$ANSWERS"
DOCKER
printf '#!/bin/sh\nexit 0\n' >"$fake/sleep"
chmod +x "$fake/docker" "$fake/sleep"
export ANSWERS=$fake/answers PATH=$fake:$PATH

expect() {
  local wanted=$1 text=$2 output status=0
  shift 2
  printf '%s\n' "$@" >"$ANSWERS"
  [ -n "$*" ] || : >"$ANSWERS"
  output=$("$spool" drain 2>&1) || status=$?
  [ "$status" -eq "$wanted" ] || { echo "FAIL $text: exit $status, expected $wanted: $output"; exit 1; }
  grep -qF "$text" <<<"$output" || { echo "FAIL \"$text\" is missing in: $output"; exit 1; }
  echo "PASS $text"
}

expect 0 "the spool is empty" 0
expect 0 "300 bytes of events wait" 100,200 100,0 0,0
expect 1 "cannot look into the spool" ""
SPOOL_PATIENCE=0 expect 1 "7 bytes of events wait and it does not get less" 7
if "$spool" 2>/dev/null; then echo "FAIL a call without a word was taken"; exit 1; fi
echo "PASS a call without a word is refused"
