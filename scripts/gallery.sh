#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"

case "${1:-}" in
  '') options=() ;;
  --update) options=(--update-snapshots=changed) ;;
  *) echo "usage: scripts/gallery.sh [--update]" >&2; exit 64 ;;
esac

(cd web && node_modules/.bin/vite build --mode gallery --logLevel warn)
mkdir -p docs/gallery e2e/test-results
docker run --rm --network none --ipc private --shm-size 1g --user "$(id -u):$(id -g)" --env HOME=/tmp --env CI="${CI:-}" \
  --volume "$root:/repo:ro" --volume "$root/docs/gallery:/repo/docs/gallery" --volume "$root/e2e/test-results:/repo/e2e/test-results" \
  --workdir /repo/e2e "$(image PLAYWRIGHT)" node_modules/.bin/playwright test --config gallery.config.ts "${options[@]}"
