#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"

in_container() {
  local tool=$1
  shift
  mkdir -p .local/cache
  docker run --rm --user "$(id -u):$(id -g)" --volume "$root:/repo" --workdir /repo \
    --env HOME=/repo/.local/cache --env MAVEN_USER_HOME=/repo/.local/cache/m2 "$(image "$tool")" "$@"
}

build_pages() {
  if [[ $(node --version 2>/dev/null || true) == v24.* ]]; then
    [ web/node_modules/.package-lock.json -nt web/package-lock.json ] || npm --prefix web ci --ignore-scripts --no-fund --silent
    npm --prefix web run --silent build
  else
    in_container NODE sh -c 'npm --prefix web ci --ignore-scripts --no-fund --silent && npm --prefix web run --silent build'
  fi
}

build_jars() {
  local arguments=(-q package -DskipTests)
  if [[ $(java -version 2>&1 || true) == *'version "25'* ]]; then
    ./mvnw "${arguments[@]}"
  else
    in_container JDK ./mvnw -Dmaven.repo.local=/repo/.local/cache/m2/repository "${arguments[@]}"
  fi
}

build_images() {
  local name jar
  for name in "${images[@]}"; do
    jar=services/$name/target/$name.jar
    [ "$name" != brokers ] || jar=tools/brokers/target/brokers-image.jar
    docker build --quiet --build-arg "JRE_IMAGE=$(image JRE)" --build-arg "JAR=$jar" \
      --tag "faultline/$name:local" --file deploy/Dockerfile . >/dev/null
  done
}

case "${1:-all}" in
  all) build_pages; build_jars; build_images ;;
  pages) build_pages ;;
  jars) build_jars ;;
  images) build_images ;;
  *) echo "usage: scripts/build.sh [pages|jars|images]" >&2; exit 64 ;;
esac
