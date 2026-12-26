#!/usr/bin/env bash
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
project=faultline-oss
# shellcheck disable=SC2034
images=(gateway intake inventory fault brokers simnet)
# shellcheck disable=SC2034
secrets_dir=${FAULTLINE_SECRETS_DIR:-$root/secrets}

image() {
  sed -n "s/^$1_IMAGE=//p" "$root/deploy/compose/images.txt"
}

compose() {
  docker compose --project-name "$project" --env-file "$root/deploy/compose/images.txt" \
    --file "$root/deploy/compose/compose.yaml" --profile full "$@"
}

refuse() {
  echo "$*" >&2
  exit 1
}
