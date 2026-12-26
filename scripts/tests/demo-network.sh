#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH=scripts python3 - <<'PYTHON'
import collections
import io
import pathlib
import tempfile

import demo_network

MADE = {slug: demo_network.network(slug) for slug in demo_network.OPERATORS}
ROWS = {slug: made.rows for slug, made in MADE.items()}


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
        others = f"{row.get('powered_by', '')};{row.get('depends_on', '')}".split(";")
        if row["parent_dn"] not in seen or not set(filter(None, others)) <= seen:
            raise SystemExit(f"FAIL {row['dn']} stands before its parent, its power unit or its uplink")
        seen.add(row["dn"])
    check(f"every name of {slug} once, parents first", len(seen), len(rows) + 1)
    serials = [row["serial"] for row in rows if "serial" in row]
    check(f"every serial of {slug} once", len(set(serials)), len(serials))
    check(f"{slug} is the same each time and fits one file", [written(slug) == written(slug), len(written(slug)) < 10 * 1024 * 1024], [True, True])
places = {row["name"]: row["parent_dn"] for row in veldmark if row["kind"] == "MANAGED_ELEMENT"}
check("NR-AGG-03 stands at NR-S014", places["NR-AGG-03"], "Region=NR/Site=NR-S014")
check("NR-AGG-06 and NR-AGG-07 share a site", places["NR-AGG-06"], places["NR-AGG-07"])
check("the story has its base stations", all(f"NR-GNB-{number:03d}" in places for number in range(31, 38)), True)
needs = {row["name"]: [dn.rpartition("=")[2] for dn in row["depends_on"].split(";")] for row in veldmark if "depends_on" in row}
check("NR-AGG-03 hangs on one fibre", needs["NR-AGG-03"], ["NR-FIB-12"])
ends = [port for fibre, port in MADE["veldmark"].lines if fibre == "Fibre=NR-FIB-12"]
check("NR-FIB-12 joins port 7 of the core and port 1", [(port.split("/")[2], port.rpartition("=")[2]) for port in ends], [("ManagedElement=NR-CORE-01", "7"), ("ManagedElement=NR-AGG-03", "1")])
for slug, made in MADE.items():
    stands = {row["dn"].split("ManagedElement=")[1].split("/")[0] + " " + row["name"] for row in ROWS[slug] if row["kind"] == "PORT"}
    check(f"every fibre of {slug} joins two ports that exist", [link for link in made.links if not {f"{link[1]} {link[2]}", f"{link[3]} {link[4]}"} <= stands], [])
check("NR-FIB-12 is told as a link", ("NR-FIB-12", "NR-CORE-01", 7, "NR-AGG-03", 1) in MADE["veldmark"].links, True)
check("another seed, another network", demo_network.network("veldmark", 7).rows == ROWS["veldmark"], False)
check("what hangs on NR-AGG-03", sorted(name for name, others in needs.items() if "NR-AGG-03" in others), [f"NR-GNB-{number:03d}" for number in range(31, 38)])
check("NR-GNB-037 has two ways", needs["NR-GNB-037"], ["NR-AGG-03", "NR-AGG-04"])
for slug, count in (("veldmark", 600), ("ostrel", 40)):
    check(f"services of {slug}, each code once", [len(MADE[slug].services), len({one.code for one in MADE[slug].services})], [count, count])
    known = {row["dn"] for row in ROWS[slug]}
    check(f"services of {slug} need what is there", all(set(need.providers) <= known for one in MADE[slug].services for need in one.needs), True)
services = {one.code: one for one in MADE["veldmark"].services}
urgent = [one for one in services.values() if one.criticality == "emergency"]
check("four emergency services, 60 for business", [len(urgent), sum("-BIZ-" in code for code in services)], [4, 60])
check("emergency calls need 4 of 7", [(need.least, len(need.providers)) for need in services["VLD-EMERG-NR"].needs], [(4, 7)])
check("the bakery needs NR-AGG-03", [services["VLD-BIZ-0042"].customer, services["VLD-BIZ-0042"].needs[0].providers[0].rpartition("=")[2]], ["Lindqvist Bakery Group", "NR-AGG-03"])
large = [name for name, place in places.items() if place == "Region=EH/Site=EH-S020"]
fed = {row["powered_by"] for row in veldmark if row["name"] in large}
check("one power unit feeds a site with 9 elements", [len(large), len(fed), ";" in next(iter(fed))], [9, 1, False])
with tempfile.TemporaryDirectory() as empty:
    target = pathlib.Path(empty, "not", "there")
    demo_network.files(target, demo_network.SEED)
    check("the files get their folder", sorted(file.name for file in target.iterdir()), ["ostrel-links.csv", "ostrel.csv", "veldmark-links.csv", "veldmark.csv"])
PYTHON
