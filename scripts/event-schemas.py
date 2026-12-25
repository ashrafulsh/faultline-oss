#!/usr/bin/env python3
import json
import os
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
FOLDER = "contracts/events"
PAGE = ROOT / "docs" / "events.md"
WORDS = {"title", "description", "$comment", "examples"}


NAMED = {"properties", "patternProperties", "$defs", "dependentSchemas"}


def breaks(old, new, place="", names=False):
    if not isinstance(old, dict) or not isinstance(new, dict):
        if json.dumps(old, sort_keys=True) != json.dumps(new, sort_keys=True):
            yield f"{place or '/'} changed from {json.dumps(old)} to {json.dumps(new)}"
        return
    words = set() if names else WORDS
    for key in sorted(old.keys() - words):
        if key in new:
            yield from breaks(in_order(key, old[key]), in_order(key, new[key]), f"{place}/{key}", not names and key in NAMED)
        else:
            yield f"{place}/{key} was removed"
    if not names:
        for key in sorted(new.keys() - old.keys() - words):
            yield f"{place}/{key} was added"


def in_order(key, value):
    return sorted(value, key=json.dumps) if key in ("required", "enum") and isinstance(value, list) else value


def git(*arguments):
    return subprocess.run(["git", "-C", str(ROOT), *arguments], capture_output=True, text=True, check=True).stdout


def check(base):
    faults = 0
    known = git("ls-tree", "-r", "--name-only", base, "--", FOLDER).split()
    for path in known:
        file = ROOT / path
        if file.exists():
            found = list(breaks(json.loads(git("show", f"{base}:{path}")), json.loads(file.read_text(encoding="utf-8"))))
        else:
            found = ["the schema was removed"]
        for fault in found:
            print(f"{path}: {fault}. Readers of this version would break, so make a new version.")
        faults += len(found)
    print(f"event schemas: {len(known)} compared with {base}, {faults} breaks")
    return 1 if faults else 0


def kind(field):
    if "enum" in field:
        words = ", ".join(f"`{value}`" for value in field["enum"] if value is not None)
        return "one of " + words + (" or empty" if None in field["enum"] else "")
    size = f", at most {field['maxLength']:,} characters" if "maxLength" in field else ""
    kinds = field.get("type", "any")
    kinds = [kinds] if isinstance(kinds, str) else kinds
    word = field.get("format", " or ".join(name for name in kinds if name != "null"))
    return word + size + (" or empty" if "null" in kinds else "")


def catalogue():
    lines = [
        "# Events",
        "",
        "Made from `contracts/events/` by `scripts/event-schemas.py --write`. A version may only gain optional fields; anything else is a new version. Readers ignore fields they do not know.",
        "",
        "Every record carries the headers `message_id`, `tenant_id`, `type`, `schema_version` and `occurred_at`. Its key begins with the tenant. A record that cannot be read or belongs to no known tenant goes to `<topic>.dlt.<consumer group>` with the reason in `dlt-reason`. Only `inventory.tenant-changed.v1` may name a tenant that a service does not know yet.",
    ]
    for file in sorted((ROOT / FOLDER).glob("*.schema.json")):
        schema = json.loads(file.read_text(encoding="utf-8"))
        needed = schema.get("required", [])
        lines += ["", f"## `{file.name.removesuffix('.schema.json')}`", "", f"{schema['title']}.", "", "| Field | Kind | Always there | |", "|---|---|---|---|"]
        for name, field in schema["properties"].items():
            lines.append(f"| `{name}` | {kind(field)} | {'yes' if name in needed else 'no'} | {field.get('description', '')} |")
    return "\n".join(lines) + "\n"


if sys.argv[1:] == ["--write"]:
    PAGE.write_text(catalogue(), encoding="utf-8")
    sys.exit(0)
if len(sys.argv) == 3:
    old, new = (json.loads(pathlib.Path(name).read_text(encoding="utf-8")) for name in sys.argv[1:])
    faults = list(breaks(old, new))
    print("\n".join(faults))
    sys.exit(1 if faults else 0)
if not PAGE.exists() or PAGE.read_text(encoding="utf-8") != catalogue():
    print("docs/events.md is not what the schemas say; run scripts/event-schemas.py --write")
    sys.exit(1)
sys.exit(check(os.environ.get("FAULTLINE_BASE", "origin/dev")))
