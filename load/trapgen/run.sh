#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../../scripts/lib.sh"

network=faultline-trapgen
label=com.docker.compose.project=faultline-trapgen
seconds=${SECONDS_PER_RUN:-10}
rates=("${@:-10000}")
[ $# -gt 0 ] || rates=(10000 40000 80000)
for rate in "${rates[@]}"; do
  [[ "$rate" =~ ^[1-9][0-9]*$ ]] || { echo "usage: load/trapgen/run.sh [<traps per second>]..." >&2; exit 64; }
done

clean() {
  local ids
  mapfile -t ids < <(docker ps --all --quiet --filter "label=$label")
  [ "${#ids[@]}" -eq 0 ] || docker rm --force "${ids[@]}" >/dev/null
  docker network rm "$network" >/dev/null 2>&1 || true
}

trapgen() {
  local name=$1
  shift
  local options=()
  while [ "$1" != -- ]; do options+=("$1"); shift; done
  shift
  docker run --label "$label" --network "$network" --name "faultline-trapgen-$name" --network-alias "$name" \
    --memory 256m --memory-swap 256m --cap-drop ALL --security-opt no-new-privileges:true --user 10001:10001 --read-only \
    --volume "$root/load/trapgen/target:/trapgen:ro" "${options[@]}" "$(image JRE)" \
    java -XX:InitialRAMPercentage=60 -XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError \
    -cp '/trapgen/trapgen.jar:/trapgen/lib/*' dev.faultline.trapgen.Trapgen "$@"
}

wait_for_the_sink() {
  for _ in $(seq 100); do
    [[ "$(docker logs "faultline-trapgen-$1" 2>&1)" != *listening* ]] || return 0
    sleep 0.2
  done
  refuse "the sink does not listen: $(docker logs --tail 5 "faultline-trapgen-$1" 2>&1)"
}

mkdir -p "$root/.local"
exec 9>"$root/.local/trapgen.lock"
flock --nonblock 9 || refuse "another run of trapgen is going on"
"$root/mvnw" -q -f "$root/pom.xml" package -DskipTests -Dspotless.check.skip=true -pl :trapgen
clean
trap clean EXIT
docker network create --internal --label "$label" "$network" >/dev/null
results=$root/load/trapgen/target/runs.jsonl
: >"$results"
for rate in "${rates[@]}"; do
  trapgen "sink$rate" --detach -- sink 21160 >/dev/null
  wait_for_the_sink "sink$rate"
  sent=$(trapgen "send$rate" --rm -- send "sink$rate" 21160 "$rate" "$seconds")
  docker wait "faultline-trapgen-sink$rate" >/dev/null
  received=$(docker logs "faultline-trapgen-sink$rate" 2>/dev/null | tail -n 1)
  printf '%s\t%s\n' "$sent" "$received" | tee -a "$results"
done
python3 - "$results" <<'PYTHON'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as lines:
    runs = [{**json.loads(sent), **json.loads(received)} for sent, received in (line.split("\t") for line in lines)]
print("wanted/s  achieved/s  late  received  dropped by the system")
for run in runs:
    print(f"{run['wanted']:8}  {run['achieved']:10}  {run['lateShare']:4.0%}  {run['received']:8}  {run['droppedByTheSystem']}")
behind = min((run["wanted"] for run in runs if not run["kept"]), default=None)
print(f"the tool falls behind at {behind} traps per second" if behind else f"the tool kept up to {max(run['wanted'] for run in runs)} traps per second")
unknown = [run["wanted"] for run in runs if run["received"] + run["droppedByTheSystem"] != run["sent"]]
if unknown:
    sys.exit(f"received and dropped are not what was sent at: {unknown}")
PYTHON
