#!/usr/bin/env bash
set -euo pipefail

check="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/check.sh"

refuses() {
  local wanted=$1 text=$2 output status=0
  shift 2
  output=$(FAULTLINE_FREE_MIB=3071 "$check" "$@" 2>&1) || status=$?
  [ "$status" -eq "$wanted" ] || { echo "FAIL $text: exit $status, expected $wanted: $output"; exit 1; }
  grep -qF "$text" <<<"$output" || { echo "FAIL \"$text\" is missing in: $output"; exit 1; }
  echo "PASS $text"
}

refuses 1 "the integration tests need 3072 MiB of free memory, measured 3071 MiB" --only java_tests
refuses 64 "usage:" --only nothing
