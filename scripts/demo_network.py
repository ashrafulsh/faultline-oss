#!/usr/bin/env python3
import collections
import csv
import random
import sys

SEED = 20270101
COLUMNS = "dn,kind,name,role,vendor,model,serial,lifecycle,parent_dn,mgmt_address,mgmt_port,powered_by".split(",")
LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

Role = collections.namedtuple("Role", "code digits vendor models ports interfaces")
ROLES = {
    "CORE_ROUTER": Role("CORE", 2, "Kvitholm Networks", ["KN-9800", "KN-9820"], 24, 24),
    "AGG_ROUTER": Role("AGG", 2, "Kvitholm Networks", ["KN-5400", "KN-5410"], 24, 24),
    "ACCESS_ROUTER": Role("ACC", 3, "Larkspur Systems", ["LS-320", "LS-340"], 16, 16),
    "GNODEB": Role("GNB", 3, "Tarnfell Radio", ["TR-78M", "TR-35C"], 4, 4),
    "OLT": Role("OLT", 3, "Brisling Optics", ["BO-32X", "BO-32G"], 32, 16),
    "ONT_SHELF": Role("ONT", 3, "Brisling Optics", ["BO-S4"], 4, 1),
}
CORE_CARDS = 3
WITH_AGENT = {"CORE_ROUTER", "AGG_ROUTER", "ACCESS_ROUTER"}

Region = collections.namedtuple("Region", "name sites units counts")
Operator = collections.namedtuple("Operator", "regions address first_port access_ports")
VELDMARK_REGION = {"CORE_ROUTER": 2, "AGG_ROUTER": 8, "ACCESS_ROUTER": 40, "GNODEB": 100, "OLT": 50, "ONT_SHELF": 200}
OPERATORS = {
    "veldmark": Operator(
        [Region(name, 110, 100, VELDMARK_REGION) for name in ("NR", "EH", "SM", "WM")], "10.211.7.10", 10_001, 16
    ),
    "ostrel": Operator(
        [Region("HD", 40, 30, {"CORE_ROUTER": 1, "AGG_ROUTER": 4, "ACCESS_ROUTER": 15, "OLT": 5, "ONT_SHELF": 65})],
        "10.211.7.138",
        10_201,
        8,
    ),
}
FIRST_AGGREGATION_SITE = 11
SAME_SITE = {7: 6}
LARGE_SITE = 20
AT_THE_LARGE_SITE = {"ACCESS_ROUTER": 1, "GNODEB": 2, "ONT_SHELF": 6}


class Network:
    def __init__(self, operator):
        self.operator = operator
        self.chance = random.Random(f"{SEED} {operator.address}")
        self.next_port = operator.first_port
        self.rows = []

    def add(self, parent, kind, in_name, name, **more):
        dn = f"{parent}/{in_name}={name}" if parent else f"{in_name}={name}"
        row = {"dn": dn, "kind": kind, "name": name, "lifecycle": "installed", "parent_dn": parent}
        self.rows.append(row | more)
        return dn

    def serial(self, code):
        return f"{code}-{''.join(self.chance.choices(LETTERS, k=10))}"

    def region(self, region):
        top = self.add("", "REGION", "Region", region.name)
        sites = [self.add(top, "SITE", "Site", f"{region.name}-S{number:03d}") for number in range(1, region.sites + 1)]
        places = self.places(region)
        units = self.units(region, sites, places)
        for role, number, site in places:
            self.element(region.name, sites[site - 1], role, number, units.get(site, []))

    def places(self, region):
        places = []
        for number in range(1, region.counts["CORE_ROUTER"] + 1):
            places.append(("CORE_ROUTER", number, number))
        for number in range(1, region.counts["AGG_ROUTER"] + 1):
            places.append(("AGG_ROUTER", number, FIRST_AGGREGATION_SITE + SAME_SITE.get(number, number)))
        taken = {site for _, _, site in places} | {LARGE_SITE}
        free = [site for site in range(1, region.sites + 1) if site not in taken]
        self.chance.shuffle(free)
        turn = 0
        for role in ("ACCESS_ROUTER", "GNODEB", "OLT", "ONT_SHELF"):
            for number in range(1, region.counts.get(role, 0) + 1):
                if number <= AT_THE_LARGE_SITE.get(role, 0) and region.name == "EH":
                    places.append((role, number, LARGE_SITE))
                else:
                    places.append((role, number, free[turn % len(free)]))
                    turn += 1
        return places

    def units(self, region, sites, places):
        twice = sorted({site for role, _, site in places if role in ("CORE_ROUTER", "AGG_ROUTER")})
        once = [site for site in range(1, region.sites + 1) if site not in twice and site != LARGE_SITE]
        wanted = region.units - 2 * len(twice) - 1
        counts = dict.fromkeys(twice, 2) | {LARGE_SITE: 1} | dict.fromkeys(sorted(self.chance.sample(once, wanted)), 1)
        return {site: [self.unit(sites[site - 1], number) for number in range(1, count + 1)] for site, count in counts.items()}

    def unit(self, site, number):
        return self.add(
            site,
            "POWER_UNIT",
            "PowerUnit",
            f"{site.rpartition('=')[2]}-PSU-{number}",
            vendor="Ostermark Power",
            model="OP-48",
            serial=self.serial("OP"),
        )

    def element(self, region, site, role, number, units):
        about = ROLES[role]
        name = f"{region}-{about.code}-{number:0{about.digits}d}"
        element = self.add(
            site,
            "MANAGED_ELEMENT",
            "ManagedElement",
            name,
            role=role,
            vendor=about.vendor,
            model=self.chance.choice(about.models),
            serial=self.serial(about.code),
            powered_by=";".join(units),
            **(self.management() if role in WITH_AGENT else {}),
        )
        cards = [self.card(element, card) for card in range(1, CORE_CARDS + 1)] if role == "CORE_ROUTER" else [element]
        ports = self.operator.access_ports if role == "ACCESS_ROUTER" else about.ports
        for port in range(1, ports + 1):
            dn = self.add(cards[(port - 1) * len(cards) // ports], "PORT", "Port", str(port))
            if port <= about.interfaces:
                self.add(dn, "INTERFACE", "Interface", f"if{port}")
        if role == "GNODEB":
            for sector in range(1, 4):
                self.add(element, "CELL", "Cell", f"{name}-{sector}")

    def card(self, element, number):
        return self.add(element, "CARD", "Card", str(number), vendor="Kvitholm Networks", model="KN-8P", serial=self.serial("CARD"))

    def management(self):
        self.next_port += 1
        return {"mgmt_address": self.operator.address, "mgmt_port": self.next_port - 1}


def network(slug):
    operator = OPERATORS[slug]
    made = Network(operator)
    for region in operator.regions:
        made.region(region)
    return made.rows


def write(slug, target):
    lines = csv.DictWriter(target, COLUMNS, restval="", lineterminator="\n")
    lines.writeheader()
    lines.writerows(network(slug))


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in OPERATORS:
        sys.exit(f"usage: scripts/demo_network.py {'|'.join(OPERATORS)}")
    write(sys.argv[1], sys.stdout)
