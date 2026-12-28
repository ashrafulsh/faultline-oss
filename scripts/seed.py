#!/usr/bin/env python3
import html
import http.cookiejar
import io
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

sys.dont_write_bytecode = True

import demo_network
import people
import simnet

SERVER = os.environ.get("FAULTLINE_GATEWAY", "http://localhost:21100")
INVENTORY = f"{SERVER}/api/inventory/v1"
IMPORTS = f"{INVENTORY}/imports"
ENGINEERS = {"veldmark": "ines.varga", "ostrel": "rita.moura"}
ADMINISTRATOR = "root.platform"
INTAKE = f"{SERVER}/api/intake/v1"
RANGES = f"{INTAKE}/tenant-source-ranges"
DEVICES = {
    "11111111-1111-7111-8111-111111111111": "10.211.7.0/25",
    "22222222-2222-7222-8222-222222222222": "10.211.7.128/25",
}
SPEAKER = {"name": "NR-ACC-010", "channel": "SYSLOG_UDP", "syslog": {"host": "NR-ACC-010", "address": "10.211.7.10"}, "enabled": True}
CELLS = {"name": "NR-GNB-031", "channel": "VES", "enabled": True}
CODE_TIME = 30
PATIENCE = 900
PACE = 1 / 15
MOST = 200


class Console:
    def __init__(self, person):
        login = people.logins().get(person) or sys.exit(f"{person} has no login yet; start the stack first: scripts/up.sh core")
        policy = http.cookiejar.DefaultCookiePolicy(secure_protocols=("https", "http"))
        cookies = urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy))
        self.browser = urllib.request.build_opener(urllib.request.ProxyHandler({}), cookies)
        page = self.answer(f"{SERVER}/login")
        page = self.fill(page, username=person, password=login["password"])
        if 'name="otp"' in page:
            page = self.give_code(page, login["seed"])
        self.next = 0
        session = json.loads(self.answer(f"{SERVER}/api/session"))
        self.token = session["csrfToken"]

    def answer(self, url, data=None, headers=None, method=None):
        try:
            with self.browser.open(urllib.request.Request(url, data=data, headers=headers or {}, method=method), timeout=60) as response:
                self.tag = response.headers.get("ETag")
                return response.read().decode()
        except urllib.error.HTTPError as refused:
            sys.exit(f"{urllib.parse.urlsplit(url).path} answered {refused.code}: {refused.read().decode(errors='replace')[:500]}")
        except OSError as away:
            sys.exit(f"{urllib.parse.urlsplit(url).netloc} does not answer; is the stack up? {away}")

    def fill(self, page, **fields):
        form = re.search(r'<form[^>]*\baction="([^"]+)"', page) or sys.exit("the sign-in page has no form")
        return self.answer(html.unescape(form.group(1)), urllib.parse.urlencode(fields).encode())

    def give_code(self, page, seed):
        after = self.fill(page, otp=people.one_time_code(seed))
        if 'name="otp"' not in after:
            return after
        time.sleep(CODE_TIME - time.time() % CODE_TIME)
        return self.fill(after, otp=people.one_time_code(seed))

    def ask(self, path, body=None, version=None, method=None, service=INVENTORY):
        time.sleep(max(0, self.next - time.monotonic()))
        self.next = time.monotonic() + PACE
        headers = {"X-CSRF-Token": self.token}
        if body is not None:
            headers |= {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
        if version is not None:
            headers["If-Match"] = f'"{version}"'
        return json.loads(self.answer(f"{service}/{path}", None if body is None else json.dumps(body).encode(), headers, method))

    def every(self, path, service=INVENTORY, **wish):
        cursor = None
        while True:
            page = self.ask(f"{path}?{urllib.parse.urlencode(wish | {'limit': MOST} | ({'cursor': cursor} if cursor else {}))}", service=service)
            yield from page["items"]
            cursor = page["nextCursor"]
            if cursor is None:
                return

    def ids(self, network):
        found = {one["dn"]: one["id"] for kind in ("FIBRE", "MANAGED_ELEMENT") for one in self.every("resources", kind=kind)}
        sites = {port.split("/ManagedElement=")[0] for _, port in network.lines}
        names = {one["dn"]: one["id"] for one in self.every("resources", kind="SITE") if one["dn"] in sites}
        for site in names.values():
            found |= {one["dn"]: one["id"] for one in self.every("resources", kind="PORT", site=site)}
        return found

    def join(self, network, ids):
        made = 0
        for fibre in dict.fromkeys(fibre for fibre, _ in network.lines):
            ends = {view["other"]["id"] for view in self.every(f"resources/{ids[fibre]}/relations")}
            for port in [port for name, port in network.lines if name == fibre and ids[port] not in ends]:
                self.ask("relations", {"type": "CONNECTS", "fromId": ids[fibre], "toId": ids[port]})
                made += 1
        return made

    def serve(self, network, ids):
        known = {one["code"]: one for one in self.every("services")}
        made = 0
        for service in network.services:
            one = known.get(service.code)
            if one is None:
                wish = {"name": service.name, "code": service.code, "kind": service.kind, "criticality": service.criticality, "state": "active", "customerRef": service.customer}
                one = self.ask("services", wish)
                made += 1
            if one["version"] == 1:
                groups = [{"name": need.name, "minUp": need.least, "providers": [{"type": "RESOURCE", "id": ids[dn]} for dn in need.providers]} for need in service.needs]
                self.ask(f"services/{one['id']}/dependencies", {"groups": groups}, version=1, method="PUT")
        return made

    def load(self, slug):
        content = io.StringIO()
        demo_network.write(slug, content)
        headers = {"Content-Type": "text/csv", "X-CSRF-Token": self.token, "Idempotency-Key": str(uuid.uuid4())}
        wish = urllib.parse.urlencode({"mode": "APPLY", "fileName": f"{slug}.csv"})
        file = json.loads(self.answer(f"{IMPORTS}?{wish}", content.getvalue().encode(), headers))
        end = time.monotonic() + PATIENCE
        while file["state"] in ("WAITING", "RUNNING") and time.monotonic() < end:
            time.sleep(1)
            file = json.loads(self.answer(f"{IMPORTS}/{file['id']}"))
        return file

    def source(self, wanted):
        known = [one for one in self.every("sources", service=INTAKE) if one["name"] == wanted["name"]]
        return known[0] if known else self.ask("sources", wanted, service=INTAKE)

    def let_in(self, device):
        source = self.source(device)
        login = self.ask(f"sources/{source['id']}/ves-secret", version=source["version"], method="PUT", service=INTAKE)
        simnet.ask("PUT", f"/elements/{device['name']}/ves-login", {"user": login["userName"], "password": login["secret"]})

    def give_ranges(self):
        for tenant, wanted in DEVICES.items():
            known = json.loads(self.answer(f"{RANGES}/{tenant}"))["ranges"]
            if wanted not in known:
                headers = {"Content-Type": "application/json", "X-CSRF-Token": self.token, "If-Match": self.tag}
                self.answer(f"{RANGES}/{tenant}", json.dumps({"ranges": [*known, wanted]}).encode(), headers, "PUT")


def main():
    if sys.argv[1:] not in ([], ["devices"]):
        sys.exit("usage: scripts/seed.sh [devices]")
    Console(ADMINISTRATOR).give_ranges()
    for slug, person in ENGINEERS.items():
        begin = time.monotonic()
        console = Console(person)
        if slug == "veldmark":
            console.source(SPEAKER)
            console.let_in(CELLS)
            print(f"{SPEAKER['name']} may send syslog lines, {CELLS['name']} VES events")
            if sys.argv[1:]:
                return
        file = console.load(slug)
        sums = ", ".join(f"{file[name]} {name}" for name in ("created", "updated", "same", "failed"))
        print(f"{slug}: {file['state']}, {file['rowsDone']} of {file['rows']} rows in {time.monotonic() - begin:.0f} s, {sums}")
        if file["state"] != "DONE":
            sys.exit(f"the demo network of {slug} is not complete; see {IMPORTS}/{file['id']}/rows?outcome=ERROR")
        network = demo_network.network(slug)
        ids = console.ids(network)
        print(f"{slug}: {console.join(network, ids)} ends of fibres joined, {console.serve(network, ids)} services added, {time.monotonic() - begin:.0f} s in all")


if __name__ == "__main__":
    main()
