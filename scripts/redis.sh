#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[ $# -gt 0 ] || { echo "usage: scripts/redis.sh --scan --pattern 'fl:sess:*' | scripts/redis.sh <command that only reads>" >&2; exit 64; }
# shellcheck disable=SC2016
compose exec -T redis sh -c 'REDISCLI_AUTH=$(cat /run/secrets/redis_operator) exec redis-cli --user operator "$@"' redis "$@"
