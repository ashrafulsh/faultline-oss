#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[ -t 1 ] || refuse "passwords are shown on a terminal only"
FAULTLINE_SECRETS_DIR=$secrets_dir exec "$root/scripts/people.py" show
