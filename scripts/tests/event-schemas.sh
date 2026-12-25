#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failed=0

old='{"title":"An alarm","type":"object","required":["id"],"properties":{"id":{"type":"string"},"title":{"type":"string"},"version":{"const":1},"properties":{"type":"string"},"state":{"enum":["RAISED","CLEARED"]},"reason":{"enum":["WORK",null,"POWER"]}}}'
echo "$old" >"$work/old.json"

judge() {
  local name=$1 expected=$2 change=$3 status=0
  python3 -c 'import json,sys; s=json.loads(sys.argv[1]); p=s["properties"]; exec(sys.argv[2]); print(json.dumps(s))' \
    "$old" "$change" >"$work/new.json"
  "$here/../event-schemas.py" "$work/old.json" "$work/new.json" >"$work/answer" || status=$?
  if [ "$status" = "$expected" ]; then
    echo "ok   F03 T-01 $name"
  else
    echo "FAIL F03 T-01 $name: status $status, expected $expected"
    cat "$work/answer"
    failed=1
  fi
}

judge "an optional field may be added" 0 'p["note"]={"type":"string"}'
judge "other words are no change" 0 's["title"]="A new alarm"; p["id"]["description"]="Never changes"'
judge "a field may not be removed" 1 'del p["state"]'
judge "a field called title may not be removed" 1 'del p["title"]'
judge "a type may not change" 1 'p["id"]["type"]="integer"'
judge "a new field may not be required" 1 'p["note"]={"type":"string"}; s["required"].append("note")'
judge "an old field may not become required" 1 's["required"].append("title")'
judge "a list of values may not become shorter" 1 'p["state"]["enum"].pop()'
judge "a list of values may not become longer" 1 'p["state"]["enum"].append("HELD")'
judge "a list with an empty value may be sorted in another way" 0 'p["reason"]["enum"]=["POWER","WORK",None]'
judge "the empty value may not be taken away" 1 'p["reason"]["enum"].remove(None)'
judge "a limit may not be added" 1 'p["id"]["maxLength"]=5'
judge "unknown fields may not be refused" 1 's["additionalProperties"]=False'
judge "a field called properties is a field like the others" 1 'p["properties"]["maxLength"]=5'
judge "one and true are different values" 1 'p["version"]["const"]=True'
exit "$failed"
