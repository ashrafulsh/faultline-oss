#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

options=()
case "${1:-}" in
  '') ;;
  --delete-data) options=(--volumes) ;;
  *) echo "usage: scripts/down.sh [--delete-data]" >&2; exit 64 ;;
esac
compose down "${options[@]}"
