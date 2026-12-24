#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ ${1:-} =~ ^[a-z.0-9-]+$ && ${2:-1} =~ ^[0-9]+$ && $# -le 2 ]] ||
  { echo "usage: scripts/topic.sh <topic> [<how many of the newest>]" >&2; exit 64; }
compose exec -T --env TOPIC="$1" --env WANTED="${2:-1}" kafka bash -s <<'INSIDE'
set -euo pipefail
export KAFKA_HEAP_OPTS="-Xmx96m"
cd /opt/kafka/bin
offsets() { ./kafka-get-offsets.sh --bootstrap-server localhost:9092 --topic "$TOPIC" --time "$1" | cut -d: -f2-; }
declare -A first
while IFS=: read -r partition offset; do first[$partition]=$offset; done < <(offsets earliest)
offsets latest | while IFS=: read -r partition end; do
  [ "$end" -gt "${first[$partition]}" ] || continue
  start=$((end - WANTED > first[$partition] ? end - WANTED : first[$partition]))
  ./kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic "$TOPIC" --partition "$partition" \
    --offset "$start" --max-messages $((end - start)) --timeout-ms 5000 \
    --formatter-property print.timestamp=true --formatter-property print.key=true --formatter-property print.headers=true 2>/dev/null
done | sort | tail -n "$WANTED"
INSIDE
