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

SERVER = os.environ.get("FAULTLINE_GATEWAY", "http://localhost:21100")
IMPORTS = f"{SERVER}/api/inventory/v1/imports"
ENGINEERS = {"veldmark": "ines.varga", "ostrel": "rita.moura"}
CODE_TIME = 30
PATIENCE = 900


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
        session = json.loads(self.answer(f"{SERVER}/api/session"))
        self.token = session["csrfToken"]

    def answer(self, url, data=None, headers=None):
        try:
            with self.browser.open(urllib.request.Request(url, data=data, headers=headers or {}), timeout=60) as response:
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


def main():
    for slug, person in ENGINEERS.items():
        begin = time.monotonic()
        file = Console(person).load(slug)
        sums = ", ".join(f"{file[name]} {name}" for name in ("created", "updated", "same", "failed"))
        print(f"{slug}: {file['state']}, {file['rowsDone']} of {file['rows']} rows in {time.monotonic() - begin:.0f} s, {sums}")
        if file["state"] != "DONE":
            sys.exit(f"the demo network of {slug} is not complete; see {IMPORTS}/{file['id']}/rows?outcome=ERROR")


if __name__ == "__main__":
    main()
