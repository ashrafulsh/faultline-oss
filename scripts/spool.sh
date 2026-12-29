#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[ "$*" = drain ] || { echo "usage: scripts/spool.sh drain" >&2; exit 64; }

waiting() {
  local all
  all=$(compose exec -T intake sh -c 'find "${SPOOL_FOLDER:-/data/spool}" -type f -exec stat -c %s {} +') \
    || refuse "cannot look into the spool: intake is not running"
  awk '{ sum += $1 } END { printf "%d", sum }' <<<"$all"
}

left=$(waiting)
least=$left
moved=$SECONDS
while [ "$left" -gt 0 ]; do
  [ $((SECONDS - moved)) -lt "${SPOOL_PATIENCE:-60}" ] \
    || refuse "$left bytes of events wait and it does not get less: see whether Kafka runs, and docs/runbooks/spool-filling.md"
  echo "$left bytes of events wait"
  sleep 5
  left=$(waiting)
  if [ "$left" -lt "$least" ]; then
    least=$left
    moved=$SECONDS
  fi
done
echo "the spool is empty"
