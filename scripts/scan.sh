#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
socket=()

trivy() {
  docker run --rm --volume "$root:/repo:ro" --volume "$project-trivy:/root/.cache" "${socket[@]}" \
    --workdir /repo "$(image TRIVY)" "$@"
}

secrets() {
  docker run --rm --volume "$root:/repo:ro" --workdir /repo "$(image GITLEAKS)" git --redact --no-banner \
    --log-opts="--full-history --branches --remotes --tags HEAD" .
}

semgrep() {
  docker run --rm --volume "$root:/repo:ro" --workdir /repo "$(image SEMGREP)" semgrep scan --metrics=off "$@"
}

performance() {
  local rules=(--config config/semgrep/performance.yaml) examples=config/semgrep/examples bad rule found
  found=$(semgrep --quiet --vim "${rules[@]}" "$examples")
  if grep -F .good.java <<<"$found"; then
    echo "a performance rule refuses a good example" >&2
    return 1
  fi
  for bad in "$examples"/*.bad.java; do
    rule=$(basename "$bad" .bad.java)
    [ "$(grep -F "$bad" <<<"$found" | grep -c "$rule")" -eq "$(grep -cE ' bad[A-Z][A-Za-z]*\(' "$bad")" ] ||
      { echo "the rule $rule does not find each of its bad examples" >&2; return 1; }
  done
  semgrep --error "${rules[@]}" --exclude "/$examples" .
}

code() {
  local failed=0 plain_socket=java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
  local wrapped_in_tls=/services/intake/src/main/java/dev/faultline/intake/adapter/in/tls/SyslogTlsListener.java
  performance || failed=1
  semgrep --error --config "r/$plain_socket" --exclude "$wrapped_in_tls" . || failed=1
  semgrep --error --exclude-rule "$plain_socket" --severity ERROR --severity WARNING --exclude mvnw --exclude /config/semgrep/examples \
    --config p/java --config p/typescript --config p/dockerfile --config p/github-actions --config p/secrets . || failed=1
  return "$failed"
}

files() {
  local folder skipped=(--skip-dirs .local --skip-dirs secrets --skip-dirs '**/target' --skip-dirs '**/node_modules')
  while read -r folder; do
    skipped+=(--skip-dirs "${folder%/}")
  done < <(grep -E '^[^#].*/$' .git/info/exclude || true)
  trivy filesystem --scanners vuln,misconfig,secret --severity HIGH,CRITICAL --exit-code 1 --no-progress \
    --ignorefile .trivyignore.yaml --skip-files '**/pom.xml' "${skipped[@]}" .
}

images() {
  local name failed=0 socket=(--volume /var/run/docker.sock:/var/run/docker.sock)
  for name in "${images[@]}"; do
    trivy image --scanners vuln --severity HIGH,CRITICAL --exit-code 1 --no-progress \
      --ignorefile .trivyignore.yaml "faultline/$name:local" || failed=1
  done
  return "$failed"
}

case "${1:-}" in
  secrets | code | performance | files | images) "$1" ;;
  *) echo "usage: scripts/scan.sh secrets|code|performance|files|images" >&2; exit 64 ;;
esac
