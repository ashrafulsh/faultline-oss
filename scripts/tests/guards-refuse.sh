#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
copy=$(mktemp -d)
trap 'rm -rf "$copy"' EXIT
mkdir -p "$copy/scripts"
cp "$root/scripts/guards.py" "$copy/scripts/"
cd "$copy"
git init --quiet
git config core.excludesFile /dev/null
printf 'hidden.*\nnode_modules/\n' >.gitignore

expect() {
  local wanted=$1 path=$2 content=$3 output status=0
  mkdir -p "$(dirname "$path")"
  printf '%b\n' "$content" >"$path"
  output=$(scripts/guards.py) || status=$?
  rm "$path"
  [ "$status" -eq "$wanted" ] || { echo "FAIL $path: exit $status, expected $wanted: $content: $output"; exit 1; }
  [ "$wanted" -eq 0 ] || grep -qF "$path" <<<"$output" || { echo "FAIL $path is not named: $output"; exit 1; }
}

expect 0 docs/readable.md 'text'
expect 1 docs/hidden.md 'text'
expect 1 docs/hidden.svg 'text'
expect 1 docs/api/hidden.yaml 'text'
expect 1 docs/hidden.jpg 'text'
expect 1 site/src/hidden.mdx 'text'
expect 1 screenshots/hidden.png 'text'
expect 1 hidden.md 'text'
expect 0 hidden.yaml 'text'
expect 0 docs/node_modules/tool/readme.md 'text'
expect 1 A.java 'int a; // why'
expect 1 A.java '/** why\n * more */\nint a;'
expect 0 A.java 'String url = "https://example.com/a";'
expect 0 A.java 'String block = """\n  a "quoted" // text\n  """;'
expect 1 A.java "char quote = '\"'; // why"
expect 1 a.sql 'select 1; -- why'
expect 1 a.sql 'select 1 /* why */;'
expect 0 a.sql "select 'it''s -- text';"
expect 1 a.sh 'echo a # why'
expect 1 a.sh '# why\necho a'
expect 0 a.sh '#!/bin/sh\necho "$# # text" "${a#b}" $#'
expect 1 a.yaml 'a: b # why'
expect 0 a.yaml 'a: "b # c"'
expect 1 a.py 'a = 1  # why'
expect 0 a.py 'a = "# text"'
expect 1 a.xml '<a><!-- why --></a>'
expect 1 Dockerfile '# why\nFROM scratch'
expect 1 .github/workflows/a.yml '- uses: actions/checkout@v7'
expect 1 .github/workflows/a.yml '- uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # why'
expect 0 .github/workflows/a.yml '- uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1'
expect 1 a.ts 'const a = 1 // why'
expect 1 a.tsx 'return <p>{/* why */}</p>'
expect 0 a.ts 'const url = `https://a/${b}`; const c = "// text"'
expect 1 a.css 'a { color: red } /* why */'
expect 0 a.css 'a { background: url("https://a/b") }'
expect 1 deploy/a.yaml 'ports: ["127.0.0.1:21200:80"]'
expect 1 deploy/a.yaml 'ports: ["21100:80"]'
expect 0 deploy/a.yaml 'ports: ["127.0.0.1:21100:80"]'
expect 1 deploy/a.yaml 'ports: ["21131:5514/udp"]'
expect 1 deploy/a.yaml 'ports: ["127.0.0.1:21200:5514/udp"]'
expect 0 deploy/a.yaml 'ports: ["127.0.0.1:21131:5514/udp"]'
expect 1 deploy/a.yaml 'ports:\n  - 21110:5432'
expect 1 deploy/a.yaml "ports: ['21110:5432']"
expect 1 deploy/a.yaml 'ports:\n  - "127.0.0.1:21110:5432"\n  - "21111:5432/tcp"'
expect 1 deploy/a.yaml 'ports: ["5432"]'
expect 1 deploy/a.yaml 'ports:\n  - target: 80\n    published: 5432'
expect 1 deploy/a.yaml 'a: { ports: ["21110:5432"] }'
expect 1 deploy/a.yaml 'network_mode: host'
expect 0 deploy/a.yaml 'ports:\n  - "127.0.0.1:21110:5432"\nmem_limit: 1m'
expect 1 pom.xml '<module>services/perf</module>'
expect 0 deploy/a.yaml 'user: "1000:1000"'
expect 1 images.txt 'A_IMAGE=postgres:18.7'
expect 1 .github/workflows/a.yml '- { uses: actions/checkout@v7 }'
expect 0 .github/workflows/a.yml '- { uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 }'
expect 1 .github/workflows/a.yml 'container: node:24'
expect 1 .github/workflows/a.yml 'image: node:24'
expect 1 Dockerfile 'FROM alpine:latest'
expect 0 Dockerfile 'ARG A\nFROM ${A} AS one\nFROM one\nFROM scratch'
expect 0 logo.woff2 '\xff\xfe\x00'
echo "PASS F00 T-05: guards refuse comments, hidden documents, open ports, unpinned actions and images, modules without a job"
