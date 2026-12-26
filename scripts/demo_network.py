#!/usr/bin/env python3
import collections
import csv
import pathlib
import random
import sys

SEED = 20270101
COLUMNS = "dn,kind,name,role,vendor,model,serial,lifecycle,parent_dn,mgmt_address,mgmt_port,powered_by,depends_on".split(",")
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

Service = collections.namedtuple("Service", "code name kind criticality customer needs")
Need = collections.namedtuple("Need", "name least providers")
Region = collections.namedtuple("Region", "name sites units counts")
Operator = collections.namedtuple("Operator", "regions address first_port access_ports code lines")
VELDMARK_REGION = {"CORE_ROUTER": 2, "AGG_ROUTER": 8, "ACCESS_ROUTER": 40, "GNODEB": 100, "OLT": 50, "ONT_SHELF": 200}
OPERATORS = {
    "veldmark": Operator(
        [Region(name, 110, 100, VELDMARK_REGION) for name in ("NR", "EH", "SM", "WM")], "10.211.7.10", 10_001, 16, "VLD", 504
    ),
    "ostrel": Operator(
        [Region("HD", 40, 30, {"CORE_ROUTER": 1, "AGG_ROUTER": 4, "ACCESS_ROUTER": 15, "OLT": 5, "ONT_SHELF": 65})],
        "10.211.7.138",
        10_201,
        8,
        "OST",
        28,
    ),
}
FIRST_AGGREGATION_SITE = 11
SAME_SITE = {7: 6}
LARGE_SITE = 20
AT_THE_LARGE_SITE = {"ACCESS_ROUTER": 1, "GNODEB": 2, "ONT_SHELF": 6}

STORY_ROUTER = 3
STORY_RADIOS = range(31, 38)
FIRST_FIBRE = 9
FIRST_SECOND_FIBRE = 20
FIRST_CORE_PORT = 4
CUSTOMERS = ["Halden Freight", "Norrvik Dental", "Brisk Ferries", "Osterby Schools", "Kestrel Print", "Lumen Theatre", "Tern Logistics", "Vester Clinics", "Fjordline Hotels", "Amber Stores"]


class Network:
    def __init__(self, operator, seed):
        self.operator = operator
        self.chance = random.Random(f"{seed} {operator.address}")
        self.next_port = operator.first_port
        self.rows = []
        self.named = {}
        self.ports = {}
        self.lines = []
        self.links = []
        self.services = []

    def add(self, parent, kind, in_name, name, **more):
        dn = f"{parent}/{in_name}={name}" if parent else f"{in_name}={name}"
        row = {"dn": dn, "kind": kind, "name": name, "lifecycle": "installed", "parent_dn": parent}
        self.rows.append(row | more)
        return dn

    def serial(self, code):
        return f"{code}-{''.join(self.chance.choices(LETTERS, k=10))}"

    def region(self, region):
        uplinks = self.fibres(region)
        top = self.add("", "REGION", "Region", region.name)
        sites = [self.add(top, "SITE", "Site", f"{region.name}-S{number:03d}") for number in range(1, region.sites + 1)]
        places = self.places(region)
        units = self.units(region, sites, places)
        for role, number, site in places:
            self.element(region.name, sites[site - 1], role, number, units.get(site, []), self.needs(region, role, number, uplinks))
        self.join(region)

    def fibres(self, region):
        cores, routers = region.counts["CORE_ROUTER"], region.counts["AGG_ROUTER"]
        if cores > 1:
            self.fibre(f"{region.name}-FIB-01")
        uplinks = {}
        for number in range(1, routers + 1):
            uplinks[number] = [self.fibre(f"{region.name}-FIB-{FIRST_FIBRE + number}")]
            if cores > 1 and number != STORY_ROUTER:
                uplinks[number].append(self.fibre(f"{region.name}-FIB-{FIRST_SECOND_FIBRE + number}"))
        if region.name == "NR":
            self.fibre("NR-FIB-61")
            self.fibre("NR-FIB-62")
        return uplinks

    def fibre(self, name):
        self.named[name] = self.add("", "FIBRE", "Fibre", name)
        return self.named[name]

    def needs(self, region, role, number, uplinks):
        if role == "AGG_ROUTER":
            return uplinks[number]
        if role == "GNODEB" and number in STORY_RADIOS:
            return [self.named[f"{region.name}-AGG-{router:02d}"] for router in ((3, 4) if number == STORY_RADIOS[-1] else (3,))]
        if role == "ONT_SHELF":
            return [self.named[f"{region.name}-OLT-{(number - 1) % region.counts['OLT'] + 1:03d}"]]
        if role == "CORE_ROUTER":
            return []
        routers = [router for router in range(1, region.counts["AGG_ROUTER"] + 1) if router != STORY_ROUTER or "GNODEB" not in region.counts]
        return [self.named[f"{region.name}-AGG-{routers[number % len(routers)]:02d}"]]

    def join(self, region):
        name = region.name
        for number in range(1, region.counts["AGG_ROUTER"] + 1):
            self.line(f"{name}-FIB-{FIRST_FIBRE + number}", (f"{name}-CORE-01", FIRST_CORE_PORT + number), (f"{name}-AGG-{number:02d}", 1))
            if f"{name}-FIB-{FIRST_SECOND_FIBRE + number}" in self.named:
                self.line(f"{name}-FIB-{FIRST_SECOND_FIBRE + number}", (f"{name}-CORE-02", FIRST_CORE_PORT + number), (f"{name}-AGG-{number:02d}", 2))
        if region.counts["CORE_ROUTER"] > 1:
            self.line(f"{name}-FIB-01", (f"{name}-CORE-01", 1), (f"{name}-CORE-02", 1))
        if name == "NR":
            self.line("NR-FIB-61", ("NR-AGG-06", 5))
            self.line("NR-FIB-62", ("NR-AGG-06", 6))

    def line(self, fibre, *ends):
        self.lines.extend((self.named[fibre], self.ports[end]) for end in ends)
        if len(ends) == 2:
            self.links.append((fibre, *ends[0], *ends[1]))

    def serve(self):
        regions = self.operator.regions
        code = self.operator.code
        for region in regions:
            if "GNODEB" in region.counts:
                radios = [self.named[f"{region.name}-GNB-{number:03d}"] for number in STORY_RADIOS]
                self.service(f"EMERG-{region.name}", f"Emergency calls {region.name}", "emergency", None, Need("radio", 4, radios))
        for number in range(1, 64):
            if number > 3 and (code == "VLD" or number <= 15):
                self.business(number, regions[number % len(regions)])
        for region in regions:
            for number in range(1, region.counts["AGG_ROUTER"] + 1) if code == "VLD" else ():
                router = f"{region.name}-AGG-{number:02d}"
                self.service(f"NET-{router}", f"Transport over {router}", "normal", None, Need("router", 1, [self.named[router]]), kind="RESOURCE_FACING")
        for number in range(self.operator.lines):
            region = regions[number % len(regions)]
            shelf = f"{region.name}-ONT-{number // len(regions) % region.counts['ONT_SHELF'] + 1:03d}"
            self.service(f"LINE-{number + 1:04d}", f"Fibre lines at {shelf}", "normal", None, Need("shelf", 1, [self.named[shelf]]))

    def business(self, number, region):
        customer = f"{CUSTOMERS[number % len(CUSTOMERS)]} {region.name}"
        first = f"{region.name}-ACC-{number % region.counts['ACCESS_ROUTER'] + 1:03d}"
        needs = [Need("access", 1, [self.named[first]])]
        if self.operator.code == "VLD" and number == 42:
            customer, needs = "Lindqvist Bakery Group", [Need("router", 1, [self.named["NR-AGG-03"]])]
        if self.operator.code == "VLD" and number in (61, 62):
            needs = [Need("fibre", 1, [self.named[f"NR-FIB-{number}"]]), Need("port", 1, [self.ports["NR-AGG-06", number - 56]])]
        if self.operator.code == "VLD" and number == 63:
            needs = [Need("router", 1, [self.named["NR-AGG-07"]])]
        self.service(f"BIZ-{number:04d}", f"Business line {customer}", "high", customer, *needs)

    def service(self, code, name, criticality, customer, *needs, kind="CUSTOMER"):
        self.services.append(Service(f"{self.operator.code}-{code}", name, kind, criticality, customer, needs))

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

    def element(self, region, site, role, number, units, needs):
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
            depends_on=";".join(needs),
            **(self.management() if role in WITH_AGENT else {}),
        )
        self.named[name] = element
        cards = [self.card(element, card) for card in range(1, CORE_CARDS + 1)] if role == "CORE_ROUTER" else [element]
        ports = self.operator.access_ports if role == "ACCESS_ROUTER" else about.ports
        for port in range(1, ports + 1):
            dn = self.add(cards[(port - 1) * len(cards) // ports], "PORT", "Port", str(port))
            self.ports[name, port] = dn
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


def network(slug, seed=SEED):
    operator = OPERATORS[slug]
    made = Network(operator, seed)
    for region in operator.regions:
        made.region(region)
    made.serve()
    return made


def write(slug, target, seed=SEED):
    lines = csv.DictWriter(target, COLUMNS, restval="", lineterminator="\n")
    lines.writeheader()
    lines.writerows(network(slug, seed).rows)


def files(folder, seed):
    folder = pathlib.Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    for slug in OPERATORS:
        with open(folder / f"{slug}.csv", "w", encoding="utf-8") as target:
            write(slug, target, seed)
        with open(folder / f"{slug}-links.csv", "w", encoding="utf-8") as target:
            csv.writer(target, lineterminator="\n").writerows([("fibre", "one", "one_port", "other", "other_port"), *network(slug, seed).links])


if __name__ == "__main__":
    match sys.argv[1:]:
        case [slug] if slug in OPERATORS:
            write(slug, sys.stdout)
        case ["files", folder]:
            files(folder, SEED)
        case ["files", folder, seed]:
            files(folder, int(seed))
        case _:
            sys.exit(f"usage: scripts/demo_network.py {'|'.join(OPERATORS)}, or scripts/demo_network.py files <folder> [<seed>]")
