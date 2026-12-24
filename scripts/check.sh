#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
logs=$root/target/check
all_groups=(java_tests java_format web guards event_schemas local_checks shell_lint script_tests notices)
groups=()
fast=false

usage() {
  echo "usage: scripts/check.sh [--fast] [--only <group>]..., groups: ${all_groups[*]}" >&2
  exit 64
}

while [ $# -gt 0 ]; do
  case "$1" in
    --fast) fast=true ;;
    --only)
      [[ " ${all_groups[*]} " == *" ${2:-none} "* ]] || usage
      groups+=("$2")
      shift
      ;;
    *) usage ;;
  esac
  shift
done
[ "${#groups[@]}" -gt 0 ] || groups=("${all_groups[@]}")

java_tests() {
  local options=()
  if $fast; then options+=(-DskipITs -Djacoco.skip); fi
  ./mvnw "${options[@]}" verify
}

java_format() {
  ./mvnw -q spotless:check
}

node_modules() {
  [ "$1/node_modules/.package-lock.json" -nt "$1/package-lock.json" ] || npm --prefix "$1" ci --ignore-scripts --no-fund
}

web() {
  node_modules web
  node_modules e2e
  npm --prefix web run generate
  npm --prefix web run types
  npm --prefix e2e run types
  npm --prefix web run lint
  (cd e2e && ../web/node_modules/.bin/eslint --max-warnings 0 .)
  (cd web && node_modules/.bin/vite build --outDir target/bundle && node guards/check.ts target/bundle)
  npm --prefix web test -- --coverage
  scripts/gallery.sh
}

guards() {
  scripts/permissions.py --check
  scripts/guards.py
}

event_schemas() {
  scripts/event-schemas.py
}

local_checks() {
  local check found=false
  for check in .local/checks/*; do
    [ -x "$check" ] || continue
    found=true
    "$check"
  done
  $found || echo "no local checks, nothing to run"
}

shell_lint() {
  local files
  mapfile -t files < <(git ls-files --cached --others --exclude-standard '*.sh')
  docker run --rm --volume "$root:/repo:ro" --workdir /repo "$(image SHELLCHECK)" \
    --external-sources --source-path=SCRIPTDIR --exclude=SC2016,SC2317,SC2329 "${files[@]}"
}

script_tests() {
  local test failed=0 jobs=()
  for test in scripts/tests/*.sh; do
    "$test" &
    jobs+=($!)
  done
  for test in "${jobs[@]}"; do wait "$test" || failed=1; done
  return "$failed"
}

notices() {
  scripts/notices.sh --self-test
  scripts/notices.sh --check
}

free_mib=${FAULTLINE_FREE_MIB:-$(($(awk '/^MemAvailable/ { print $2 }' /proc/meminfo) / 1024))}
if ! $fast && [[ " ${groups[*]} " == *" java_tests "* ]] && [ "$free_mib" -lt 3072 ]; then
  refuse "cannot start: the integration tests need 3072 MiB of free memory, measured $free_mib MiB; stop the stack or close other programs"
fi

mkdir -p "$logs"
declare -A running
for group in "${groups[@]}"; do
  "$group" >"$logs/$group.log" 2>&1 &
  running[$group]=$!
done

failed=0
for group in "${groups[@]}"; do
  if wait "${running[$group]}"; then
    echo "PASS $group"
  else
    failed=1
    echo "FAIL $group (log: target/check/$group.log)"
    tail -n 40 "$logs/$group.log"
  fi
done

[[ " ${groups[*]} " != *" java_tests "* ]] || awk -F'[:,]' '
  /^\[(INFO|WARNING|ERROR)\] Tests run: [0-9]+, Failures: [0-9]+, Errors: [0-9]+, Skipped: [0-9]+$/ { run += $2; bad += $4 + $6; skipped += $8 }
  END { printf "tests: %d run, %d failed, %d skipped\n", run, bad, skipped }' "$logs/java_tests.log"
exit "$failed"
