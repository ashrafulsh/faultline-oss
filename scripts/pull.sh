#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

wanted=" $* "
while IFS='=' read -r key name; do
  [ $# -eq 0 ] || [[ "$wanted" == *" ${key%_IMAGE} "* ]] || continue
  docker image inspect "$name" >/dev/null 2>&1 && continue
  echo "pulling ${name%@*}"
  output=$(docker pull --quiet "$name" 2>&1) && continue
  case "$output" in
    *429* | *toomanyrequests*) refuse "Docker Hub refuses more downloads without an account: run docker login, then start again" ;;
    *) refuse "$output" ;;
  esac
done <"$root/deploy/compose/images.txt"
echo "${*:-all} pinned images are here"
