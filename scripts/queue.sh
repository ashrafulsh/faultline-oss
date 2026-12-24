#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[ "$*" = list ] || { echo "usage: scripts/queue.sh list" >&2; exit 64; }
compose exec -T rabbitmq rabbitmqctl --quiet list_queues --vhost faultline name messages_ready messages_unacknowledged consumers
