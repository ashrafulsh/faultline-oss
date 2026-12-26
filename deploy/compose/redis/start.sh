#!/bin/sh
set -eu

account() {
  printf 'user %s on #%s %s\n' "$1" "$(tr -d '\n' <"/run/secrets/redis_$1" | sha256sum | cut -c1-64)" "$2"
}

{
  echo 'user default off'
  echo 'user health on nopass +ping'
  account gateway '~fl:sess:* ~fl:rl:* +@read +@write +@scripting +@connection +time -@dangerous -@admin -scan -randomkey -script -function'
  account inventory '~fl:*:inv:* +@read +@write +@connection -@dangerous -@admin -scan -randomkey'
  account operator '~fl:* +@read +@connection +info -keys -@admin'
} >/tmp/users.acl
exec redis-server --aclfile /tmp/users.acl --save '' --appendonly no --maxmemory 64mb --maxmemory-policy volatile-ttl
