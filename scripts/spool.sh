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

places() {
  scripts/sql.sh intake "select instance, lane, file, position from spool_position order by instance, lane" 2>/dev/null || true
}

cd "$root"
left=$(waiting)
place=$(places)
least=$left
moved=$SECONDS
while [ "$left" -gt 0 ]; do
  [ $((SECONDS - moved)) -lt "${SPOOL_PATIENCE:-60}" ] \
    || refuse "$left bytes of events wait and none is delivered: see whether Kafka runs, and docs/runbooks/spool-filling.md"
  echo "$left bytes of events wait"
  sleep 5
  left=$(waiting)
  next=$(places)
  if [ "$left" -lt "$least" ] || [ "$next" != "$place" ]; then
    least=$left
    place=$next
    moved=$SECONDS
  fi
done
echo "the spool is empty"
