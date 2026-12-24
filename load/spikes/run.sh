#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../../scripts/lib.sh"

network=faultline-spikes
output=$root/load/spikes/target/runs
label=com.docker.compose.project=faultline-spikes
APP_PASSWORD=$(openssl rand -hex 16)
POSTGRES_PASSWORD=$(openssl rand -hex 16)
SNMP_PASSWORD=$(openssl rand -hex 16)
export APP_PASSWORD POSTGRES_PASSWORD SNMP_PASSWORD

usage() {
  echo "usage: load/spikes/run.sh s1|s2|s3|s4|s5" >&2
  exit 64
}

clean() {
  local ids
  mapfile -t ids < <(docker ps --all --quiet --filter "label=$label")
  [ "${#ids[@]}" -eq 0 ] || docker rm --force --volumes "${ids[@]}" >/dev/null
  docker network rm "$network" >/dev/null 2>&1 || true
}

need_mib() {
  local free
  free=$(docker run --rm --memory 32m "$(image JRE)" awk '/^MemAvailable/ { printf "%d", $2 / 1024 }' /proc/meminfo)
  [ "$free" -ge "$1" ] || refuse "cannot start: the Docker machine has $free MiB free, this spike needs $1 MiB"
}

container() {
  local name=$1 memory=$2
  shift 2
  docker run --label "$label" --network "$network" --name "faultline-$name" --hostname "$name" --network-alias "$name" \
    --memory "$memory" --memory-swap "$memory" --cap-drop ALL --security-opt no-new-privileges:true "$@"
}

java_arguments() {
  printf '%s\n' "$(image JRE)" java -XX:InitialRAMPercentage=60 -XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError \
    -cp '/spikes/spikes.jar:/spikes/lib/*' dev.faultline.spikes.Spikes
}

java_container() {
  local name=$1 memory=$2 command
  shift 2
  mapfile -t command < <(java_arguments)
  local options=()
  while [ "$1" != -- ]; do options+=("$1"); shift; done
  shift
  container "$name" "$memory" --user 10001:10001 --read-only --volume "$root/load/spikes/target:/spikes:ro" \
    "${options[@]}" "${command[@]}" "$@"
}

wait_for() {
  local text=$1 name=$2
  for _ in $(seq 300); do
    [[ "$(docker logs "faultline-$name" 2>&1)" != *"$text"* ]] || return 0
    [ "$(docker inspect --format '{{.State.Running}}' "faultline-$name")" = true ] || break
    sleep 0.2
  done
  docker logs --tail 20 "faultline-$name" >&2
  refuse "faultline-$name does not say \"$text\""
}

start_kafka() {
  container kafka 704m --detach \
    --env KAFKA_NODE_ID=1 --env KAFKA_PROCESS_ROLES=broker,controller \
    --env KAFKA_CONTROLLER_QUORUM_VOTERS=1@127.0.0.1:9093 --env KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
    --env KAFKA_LISTENERS=INSIDE://:9092,CONTROLLER://127.0.0.1:9093 --env KAFKA_ADVERTISED_LISTENERS=INSIDE://kafka:9092 \
    --env KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=INSIDE:PLAINTEXT,CONTROLLER:PLAINTEXT \
    --env KAFKA_INTER_BROKER_LISTENER_NAME=INSIDE --env KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
    --env KAFKA_NUM_PARTITIONS=12 --env "KAFKA_HEAP_OPTS=-Xms384m -Xmx384m" "$(image KAFKA)" >/dev/null
  wait_for "Kafka Server started" kafka
}

verdict() {
  python3 - "$@" <<'PYTHON'
import json
import sys

path, number, wanted, smallest = sys.argv[1:]
with open(path, encoding="utf-8") as lines:
    runs = [json.loads(line) for line in lines if line.startswith("{")]
values = sorted(run[number] for run in runs if number in run)
span = values[-1] - values[0] if values else 0
spread = 100 * span / values[len(values) // 2] if span > int(smallest) else 0
passed = len(runs) == int(wanted) and all(run["result"] == "PASS" for run in runs)
result = "FAIL" if not passed else "UNSTABLE" if spread > 20 else "PASS"
print(f"{result} {number}: median {values[len(values) // 2] if values else 'none'}, spread {spread:.0f}%, {len(runs)} of {wanted} results")
sys.exit(result != "PASS")
PYTHON
}

s1() {
  need_mib 1400
  container postgres 640m --detach --shm-size 128m --cap-add CHOWN --cap-add SETUID --cap-add SETGID --cap-add DAC_OVERRIDE --cap-add FOWNER \
    --env POSTGRES_PASSWORD --env POSTGRES_DB=fl_spike "$(image POSTGRES)" \
    postgres -c shared_buffers=160MB -c max_connections=120 >/dev/null
  wait_for "init process complete" postgres
  until docker exec faultline-postgres pg_isready -q -h 127.0.0.1; do sleep 0.2; done
  java_container writer 320m --env POSTGRES_ADDRESS=postgres:5432 --env APP_PASSWORD --env POSTGRES_PASSWORD -- metric-store "${SECONDS_PER_RUN:-60}"
}

trap_run() {
  local name=$1 expected=$2 buffer=$3 pause=$4 rate=$5 unknown=$6
  java_container "$name" 512m --detach --env KAFKA_ADDRESS=kafka:9092 --env SNMP_PASSWORD \
    -- trap-receiver "spike.$name" "$expected" "$unknown" "$buffer" "$pause" >/dev/null
  wait_for listening "$name"
  java_container "$name-sender" 384m --env SNMP_PASSWORD -- trap-sender "$name" "$expected" "$rate" "$unknown" >&2
  [ "$(docker wait "faultline-$name")" = 0 ] || refuse "faultline-$name ended with an error"
  docker logs "faultline-$name" 2>/dev/null
}

s2() {
  need_mib 2112
  start_kafka
  local run
  for run in 1 2 3; do trap_run "trap$run" 100000 4194304 0 5000 0; done
  trap_run strangers 100000 4194304 0 5000 50000
  trap_run loss 2000 4096 5 2000 0
}

inform() {
  local user=$1 mark=$2
  shift 2
  timeout 60 docker run --rm --label "$label" --network "$network" --memory 64m --cap-drop ALL "faultline/spike-inform:local" \
    -v3 -l authPriv -u "$user" -a SHA-256 -A "$SNMP_PASSWORD" -x AES -X "$SNMP_PASSWORD" "$@" \
    receiver:10162 '' 1.3.6.1.4.1.32473.1.0.1 1.3.6.1.4.1.32473.1.1 s "$mark" >&2
}

start_receiver() {
  docker rm --force faultline-receiver >/dev/null 2>&1 || true
  java_container receiver 320m --detach --ip 10.211.8.10 --env KAFKA_ADDRESS=kafka:9092 --env SNMP_PASSWORD \
    -- inform-receiver spike.inform "$1" >/dev/null
  wait_for listening receiver
}

events_with() {
  docker rm --force faultline-topic >/dev/null 2>&1 || true
  java_container topic 192m --env KAFKA_ADDRESS=kafka:9092 -- topic spike.inform | { grep -F " $1" || true; }
}

s3() {
  need_mib 1400
  docker build --quiet --build-arg "BASE_IMAGE=$(image JRE)" --tag faultline/spike-inform:local "$root/load/spikes" >/dev/null
  start_kafka
  start_receiver 1
  local bound_to_us=false bound_to_device=true silent_while_away=false answered_after=false waiting copies wrong answered_before
  if inform bound-to-us direct -r 1 -t 3; then bound_to_us=true; fi
  if inform bound-to-device wrong -r 1 -t 1; then bound_to_device=false; fi

  java_container device 192m --detach --env SNMP_PASSWORD -- inform-device receiver >/dev/null
  wait_for "answered 3" device

  docker pause faultline-kafka >/dev/null
  inform bound-to-us retried -r 9 -t 3 &
  waiting=$!
  sleep 8
  docker unpause faultline-kafka >/dev/null
  wait "$waiting" || refuse "no answer after Kafka went on"

  docker stop faultline-kafka >/dev/null
  inform bound-to-us restarted -r 9 -t 3 &
  waiting=$!
  sleep 8
  if kill -0 "$waiting" 2>/dev/null; then silent_while_away=true; fi
  docker start faultline-kafka >/dev/null
  if wait "$waiting"; then answered_after=true; fi
  [ "$(events_with restarted | wc -l)" -ge 1 ] || answered_after=false

  start_receiver 2
  answered_before=$(docker logs faultline-device 2>&1 | grep -c ^answered)
  sleep 5
  answered_before=$(($(docker logs faultline-device 2>&1 | grep -c ^answered) - answered_before))

  wrong=$(events_with wrong | wc -l)
  copies=$(events_with retried | awk '{ print $2 }' | sort | uniq -c | awk 'NR == 1 { print $1 } END { if (NR != 1) print "ids:" NR }')
  python3 - "$bound_to_us" "$bound_to_device" "$silent_while_away" "$answered_after" "${copies:-0}" "$wrong" "$answered_before" <<'PYTHON'
import json
import sys

to_us, device_refused, silent, answered, copies, wrong, after_restart = sys.argv[1:]
checks = {
    "deliveredWhenBoundToOurEngine": to_us == "true",
    "nothingWhenBoundToTheDevice": device_refused == "true" and wrong == "0",
    "noAnswerWhileKafkaIsAway": silent == "true",
    "answerAfterThePublish": answered == "true",
    "retryIsASecondEventWithTheSameId": copies.isdigit() and int(copies) >= 2,
    "deviceGoesOnAfterOurRestart": int(after_restart) >= 3,
}
print(json.dumps({"spike": "S3", **checks, "checks": sum(checks.values()), "copies": copies, "answersAfterRestart": int(after_restart), "result": "PASS" if all(checks.values()) else "FAIL"}))
PYTHON
  java_container replay 192m --env SNMP_PASSWORD -- replay
}

s5() {
  need_mib 1300
  docker image inspect faultline/gateway:local >/dev/null || refuse "build the images first: scripts/build.sh"
  java_container fault 320m --detach -- stream-server >/dev/null
  wait_for listening fault
  container gateway 352m --env SPRING_HTTP_CLIENTS_READTIMEOUT=1h --detach --read-only --tmpfs /tmp:size=64m,mode=1777 --env FAULT_ADDRESS=fault:21104 faultline/gateway:local >/dev/null
  wait_for "Started GatewayApplication" gateway
  java_container warmup 384m -- stream-clients gateway:21100 60 >&2
  local run
  for run in 1 2 3; do
    java_container "clients$run" 384m -- stream-clients gateway:21100 "${SECONDS_PER_RUN:-300}"
  done
  docker exec faultline-gateway cat /sys/fs/cgroup/memory.peak /sys/fs/cgroup/memory.events | awk '
    NR == 1 { mib = $1 / 1048576 }
    $1 == "max" { full = $2 }
    $1 == "oom_kill" { killed = $2 }
    END { printf "{\"spike\":\"S5 gateway\",\"mostMemoryMib\":%d,\"limitMib\":352,\"timesAtTheLimit\":%d,\"killed\":%d,\"result\":\"%s\"}\n",
      mib, full, killed, (mib > 0 && mib < 352 && full + killed == 0) ? "PASS" : "FAIL" }'
}

s4() {
  java_container graph 336m -- correlation-graph
}

declare -A measured=([s1]="rowsPerSecond 3 0" [s2]="storedInKafka 5 0" [s3]="checks 2 0" [s4]="queriesPerSecond 3 0" [s5]="p95Millis 4 100")
spike=${1:-}
[ -n "${measured[${spike:-none}]:-}" ] || usage
read -r number results smallest_span <<<"${measured[$spike]}"
mkdir -p "$root/.local"
exec 9>"$root/.local/spikes.lock"
flock --nonblock 9 || refuse "another spike is running"
options=(-DskipTests)
[ "$spike" != s4 ] || options=()
"$root/mvnw" -q -f "$root/pom.xml" package "${options[@]}" -Dspotless.check.skip=true -pl :spikes
clean
trap clean EXIT
docker network create --internal --subnet 10.211.8.0/24 --label "$label" "$network" >/dev/null
mkdir -p "$output"
rm -f "${output:?}/$spike"*
"$spike" | tee "$output/$spike.jsonl"
verdict "$output/$spike.jsonl" "$number" "$results" "$smallest_span"
