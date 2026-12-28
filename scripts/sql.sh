#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ ${1:-} =~ ^(inventory|fault|intake)$ && $# -eq 2 ]] || { echo 'usage: scripts/sql.sh inventory|fault|intake "<query>"' >&2; exit 64; }
compose exec -T --env PGOPTIONS='-c default_transaction_read_only=on' postgres \
  psql --no-psqlrc --set ON_ERROR_STOP=1 --username postgres --dbname "fl_$1" --command "$2"
