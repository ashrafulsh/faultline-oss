#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

declare -A profile_mib=([core]=4800 [full]=5824)
first_port=21100
last_port=21199
spare_mib=512
watch_seconds=60

usage() {
  echo "usage: scripts/up.sh core|full [--no-build] [--host-ok] [--check-only] [--docker-free <MiB>] [--host-free <MiB>]" >&2
  exit 64
}

profile=${1:-}
[ -n "${profile_mib[${profile:-none}]:-}" ] || usage
shift
build=true
check_only=false
host_ok=false
docker_free=
host_free=
while [ $# -gt 0 ]; do
  case "$1" in
    --no-build) build=false ;;
    --host-ok) host_ok=true ;;
    --check-only) check_only=true ;;
    --docker-free) docker_free=${2:?MiB}; shift ;;
    --host-free) host_free=${2:?MiB}; shift ;;
    *) usage ;;
  esac
  shift
done
needed=$((${profile_mib[$profile]} + spare_mib))

check_files() {
  docker info >/dev/null 2>&1 || refuse "cannot start: Docker does not answer"
  python3 -c 'import sys; sys.exit(sys.version_info < (3, 10))' 2>/dev/null ||
    refuse "cannot start: Python 3.10 or newer is missing"
  [ -s "$secrets_dir/postgres_superuser" ] || ! docker volume inspect "${project}_postgres-data" >/dev/null 2>&1 ||
    refuse "cannot start: data of an earlier start exists but its passwords are gone; it may belong to another copy of this repository: start it there, or restore secrets/, or delete that data for good: scripts/down.sh --delete-data"
}

check_ports() {
  local own busy
  own=$(docker ps --filter "label=com.docker.compose.project=$project" --format '{{.Ports}}' |
    { grep -oE '127\.0\.0\.1:[0-9]+' || true; } | cut -d: -f2 | sort -u)
  busy=$(ss -Hltunp | awk -v first=$first_port -v last=$last_port '
    { port = $5; sub(/.*:/, "", port) }
    port + 0 >= first && port + 0 <= last {
      owner = match($0, /\(\("[^"]+",pid=[0-9]+/) ? substr($0, RSTART + 3, RLENGTH - 3) : "another user"
      sub(/",pid=/, " ", owner)
      print port, "(" owner ")"
    }' | sort -u | awk -v own="$own" 'BEGIN { split(own, list, "\n"); for (i in list) mine[list[i]] = 1 } !($1 in mine)')
  [ -z "$busy" ] || refuse "cannot start: ports in use: $(paste -sd, - <<<"$busy")"
}

vm_free_mib() {
  docker run --rm --memory 32m "$(image JRE)" awk '/^MemAvailable/ { printf "%d", $2 / 1024 }' /proc/meminfo
}

own_use_mib() {
  local ids
  mapfile -t ids < <(compose ps --quiet)
  [ "${#ids[@]}" -gt 0 ] || { echo 0; return; }
  docker stats --no-stream --format '{{.MemUsage}}' "${ids[@]}" | awk '
    { value = $1 + 0 }
    $1 ~ /GiB/ { value *= 1024 }
    $1 ~ /KiB/ { value /= 1024 }
    { total += value }
    END { printf "%d", total }'
}

vm_held_mib() {
  ps -eo rss=,args= | awk '/[q]emu-system.*docker/ { total += $1 } END { printf "%d", total / 1024 }'
}

check_memory() {
  local inside own reusable
  if [ -z "$docker_free" ] || [ -z "$host_free" ]; then
    inside=$(vm_free_mib)
    own=$(own_use_mib)
  fi
  [ -n "$docker_free" ] || docker_free=$((inside + own))
  [ "$docker_free" -ge "$needed" ] ||
    refuse "cannot start: the Docker machine has $docker_free MiB free, profile $profile needs $needed MiB (Docker Desktop, Settings, Resources, Memory limit: 10 GiB)"
  $host_ok && return
  if [ -z "$host_free" ]; then
    reusable=$(($(vm_held_mib) - ($(docker info --format '{{.MemTotal}}') / 1048576 - docker_free)))
    host_free=$(($(awk '/^MemAvailable/ { print $2 }' /proc/meminfo) / 1024 + (reusable > 0 ? reusable : 0)))
  fi
  [ "$host_free" -ge "$needed" ] ||
    refuse "cannot start: this computer has $host_free MiB free, profile $profile needs $needed MiB; close other programs"
}

restart_counts() {
  local ids
  mapfile -t ids < <(compose ps --all --quiet)
  [ "${#ids[@]}" -eq 0 ] || docker inspect --format '{{.Id}} {{.RestartCount}} {{.Name}}' "${ids[@]}"
}

restarted_containers() {
  awk 'NR == FNR { before[$1] = $2; next } $2 > before[$1] + 0 { sub("^/", "", $3); print "restarted " $2 - before[$1] " times: " $3 }' \
    <(printf '%s\n' "$restarts_before") <(restart_counts)
}

start() {
  compose up --detach --wait --wait-timeout 300 "$@" 9>&- && return
  restarted_containers >&2
  compose ps --all --format '{{.Name}} {{.Status}}' | grep -v '(healthy)' >&2 || true
  refuse "cannot start: a container is not healthy; look with: docker logs <name>"
}

check_files
check_ports
check_memory
if $check_only; then
  echo "ready to start $profile"
  exit
fi

mkdir -p "$root/.local"
exec 9>"$root/.local/start.lock"
flock --nonblock 9 || refuse "cannot start: another start is running"
"$root/scripts/secrets.sh"
"$root/scripts/demo_network.py" files "$root/.local/network"
chmod -R a+rX "$root/.local/network"
"$root/scripts/pull.sh" JRE POSTGRES KAFKA RABBITMQ KEYCLOAK REDIS
if [ "$profile" = full ]; then
  "$root/scripts/pull.sh" OTEL_LGTM
  export TELEMETRY_ENABLED=true
fi
if $build; then "$root/scripts/build.sh"; fi
docker run --rm --network none --read-only --tmpfs /tmp:size=16m --cap-drop ALL --memory 128m \
  --user "$(id -u):$(id -g)" --volume "$secrets_dir:/run/secrets:ro" \
  faultline/brokers:local rabbitmq /run/secrets >"$root/.local/rabbitmq_definitions"
install -m 644 "$root/.local/rabbitmq_definitions" "$secrets_dir/rabbitmq_definitions"
rm "$root/.local/rabbitmq_definitions"
SECRETS_SUM=$(find "$secrets_dir" -type f ! -name 'people.json*' -print0 | sort -z | xargs -0 cat | sha256sum | cut -c1-16)
export SECRETS_SUM

restarts_before=$(restart_counts)

started=$SECONDS
start postgres kafka rabbitmq
compose exec -T postgres bash -s <"$root/deploy/compose/postgres/init.sh"
compose run --rm --no-deps brokers
mapfile -t wanted < <(docker compose --project-name "$project" --env-file "$root/deploy/compose/images.txt" \
  --file "$root/deploy/compose/compose.yaml" --profile "$profile" config --services)
start "${wanted[@]}"
FAULTLINE_SECRETS_DIR=$secrets_dir "$root/scripts/people.py" create
echo "open http://localhost:$first_port, now watching for restarts until second $watch_seconds"
remaining=$((watch_seconds - (SECONDS - started)))
[ "$remaining" -le 0 ] || sleep "$remaining"
restarted=$(restarted_containers)
[ -z "$restarted" ] || refuse "$restarted"
echo "$profile runs, no container restarted"
