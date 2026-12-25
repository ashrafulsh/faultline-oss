#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH=scripts python3 - <<'PYTHON'
import collections
import io

import demo_network

ROWS = {slug: demo_network.network(slug) for slug in demo_network.OPERATORS}


def check(text, seen, wanted):
    if seen != wanted:
        raise SystemExit(f"FAIL {text}: {seen}, expected {wanted}")
    print(f"PASS {text}")


def written(slug):
    target = io.StringIO()
    demo_network.write(slug, target)
    return target.getvalue()


veldmark, ostrel = ROWS["veldmark"], ROWS["ostrel"]
kinds = collections.Counter(row["kind"] for row in veldmark)
roles = collections.Counter(row["role"] for row in veldmark if "role" in row)
check("sites, elements, power units and cells", [kinds[k] for k in ("SITE", "MANAGED_ELEMENT", "POWER_UNIT", "CELL")], [440, 1600, 400, 1200])
check("ports and interfaces are about 24,000", round(kinds["PORT"] + kinds["INTERFACE"], -3), 24000)
check("roles", [roles[r] for r in ("CORE_ROUTER", "AGG_ROUTER", "ACCESS_ROUTER", "GNODEB")], [8, 32, 160, 400])
check("fibre exchanges and shelves", roles["OLT"] + roles["ONT_SHELF"], 1000)
few = collections.Counter(row["kind"] for row in ostrel)
check("the small operator", [few["SITE"], few["MANAGED_ELEMENT"] + few["POWER_UNIT"]], [40, 120])
for slug, first, count in (("veldmark", 10001, 200), ("ostrel", 10201, 20)):
    ports = [row["mgmt_port"] for row in ROWS[slug] if "mgmt_port" in row]
    check(f"agents of {slug}", ports, list(range(first, first + count)))
for slug, rows in ROWS.items():
    seen = {""}
    for row in rows:
        if row["parent_dn"] not in seen or not set(filter(None, row.get("powered_by", "").split(";"))) <= seen:
            raise SystemExit(f"FAIL {row['dn']} stands before its parent or its power unit")
        seen.add(row["dn"])
    check(f"every name of {slug} once, parents first", len(seen), len(rows) + 1)
    serials = [row["serial"] for row in rows if "serial" in row]
    check(f"every serial of {slug} once", len(set(serials)), len(serials))
    check(f"{slug} is the same each time and fits one file", [written(slug) == written(slug), len(written(slug)) < 10 * 1024 * 1024], [True, True])
places = {row["name"]: row["parent_dn"] for row in veldmark if row["kind"] == "MANAGED_ELEMENT"}
check("NR-AGG-03 stands at NR-S014", places["NR-AGG-03"], "Region=NR/Site=NR-S014")
check("NR-AGG-06 and NR-AGG-07 share a site", places["NR-AGG-06"], places["NR-AGG-07"])
check("the story has its base stations", all(f"NR-GNB-{number:03d}" in places for number in range(31, 38)), True)
large = [name for name, place in places.items() if place == "Region=EH/Site=EH-S020"]
fed = {row["powered_by"] for row in veldmark if row["name"] in large}
check("one power unit feeds a site with 9 elements", [len(large), len(fed), ";" in next(iter(fed))], [9, 1, False])
PYTHON
