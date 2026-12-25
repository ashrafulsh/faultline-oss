#!/usr/bin/env python3
import base64
import hashlib
import hmac
import json
import os
import pathlib
import re
import secrets
import string
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
SECRETS = pathlib.Path(os.environ.get("FAULTLINE_SECRETS_DIR", ROOT / "secrets"))
SERVER = os.environ.get("FAULTLINE_KEYCLOAK", "http://127.0.0.1:21101")
REALM = f"{SERVER}/admin/realms/faultline"
LETTERS = string.ascii_letters + string.digits
VELDMARK = "11111111-1111-7111-8111-111111111111"
OSTREL = "22222222-2222-7222-8222-222222222222"

PEOPLE = [
    ("mira.holt", "Mira", "Holt", "noc_operator", VELDMARK),
    ("tomas.riel", "Tomas", "Riel", "noc_supervisor", VELDMARK),
    ("ines.varga", "Ines", "Varga", "network_engineer", VELDMARK),
    ("oskar.lind", "Oskar", "Lind", "service_manager", VELDMARK),
    ("petra.noor", "Petra", "Noor", "tenant_admin", VELDMARK),
    ("julian.aske", "Julian", "Aske", "auditor", VELDMARK),
    ("root.platform", "Platform", "Admin", "platform_admin", None),
    ("dario.pinho", "Dario", "Pinho", "noc_operator", OSTREL),
    ("rita.moura", "Rita", "Moura", "network_engineer", OSTREL),
]
DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))
WITH_CODE = {"noc_supervisor", "network_engineer", "tenant_admin", "platform_admin"}


def send(method, url, data, headers):
    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with DIRECT.open(request, timeout=20) as response:
            content = response.read()
            return json.loads(content) if content else None
    except urllib.error.HTTPError as refused:
        detail = refused.read().decode(errors="replace")
        sys.exit(f"Keycloak refused {method} {urllib.parse.urlsplit(url).path}: {refused.code} {detail}")
    except OSError as away:
        sys.exit(f"Keycloak does not answer at {SERVER}: {away}")


def token(client, secret):
    form = {
        "grant_type": "client_credentials",
        "client_id": client,
        "client_secret": (SECRETS / secret).read_text(encoding="utf-8"),
    }
    return send(
        "POST",
        f"{SERVER}/realms/faultline/protocol/openid-connect/token",
        urllib.parse.urlencode(form).encode(),
        {"Content-Type": "application/x-www-form-urlencoded"},
    )["access_token"]


class Admin:
    def __init__(self):
        self.headers = {
            "Authorization": f"Bearer {token('faultline-scripts', 'keycloak_scripts_client')}",
            "Content-Type": "application/json",
        }

    def call(self, method, path, body=None):
        return send(method, REALM + path, None if body is None else json.dumps(body).encode(), self.headers)

    def find(self, username):
        found = self.call("GET", "/users?" + urllib.parse.urlencode({"username": username, "exact": "true"}))
        return found[0] if found else None

    def create(self, person, login):
        username, first, last, _, tenant = person
        self.call(
            "POST",
            "/users",
            {
                "username": username,
                "firstName": first,
                "lastName": last,
                "enabled": True,
                "attributes": owned_by(tenant),
                "credentials": credentials(login),
            },
        )
        return self.find(username)

    def give_role(self, user, role):
        described = self.call("GET", f"/roles/{role}")
        self.call(
            "POST",
            f"/users/{user['id']}/role-mappings/realm",
            [{"id": described["id"], "name": role}],
        )


def owned_by(tenant):
    return {"tenant_id": [tenant]} if tenant else {}


def credentials(login):
    kept = [{"type": "password", "value": login["password"], "temporary": False}]
    if "seed" in login:
        kept.append(
            {
                "type": "otp",
                "userLabel": "demo",
                "secretData": json.dumps({"value": login["seed"]}),
                "credentialData": json.dumps(
                    {"subType": "totp", "digits": 6, "period": 30, "algorithm": "HmacSHA1", "counter": 0}
                ),
            }
        )
    return kept


def text(length):
    return "".join(secrets.choice(LETTERS) for _ in range(length))


def logins():
    file = SECRETS / "people.json"
    return json.loads(file.read_text(encoding="utf-8")) if file.exists() else {}


def new_login(role):
    return {"password": text(20)} | ({"seed": text(20)} if role in WITH_CODE else {})


def keep(known):
    draft = SECRETS / "people.json.new"
    with open(os.open(draft, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as target:
        json.dump(known, target, indent=2)
    os.replace(draft, SECRETS / "people.json")


def create():
    known = logins()
    admin = Admin()
    for person in PEOPLE:
        username, _, _, role, tenant = person
        user = admin.find(username)
        if user and user.get("attributes", {}) != owned_by(tenant):
            sys.exit(f"{username} exists with other attributes; delete the user in Keycloak first")
        if username not in known:
            known[username] = new_login(role)
            if user:
                admin.call("DELETE", f"/users/{user['id']}")
                user = None
        user = user or admin.create(person, known[username])
        admin.give_role(user, role)
    keep(known)
    print("people are ready, scripts/passwords.sh prints their logins")


def tenant_of(slug):
    if not re.fullmatch(r"[a-z][a-z0-9-]{2,30}", slug):
        sys.exit(f"{slug} is no short name of an operator")
    question = f"copy (select id from tenant where slug = '{slug}') to stdout"
    answer = subprocess.run(
        [ROOT / "scripts" / "sql.sh", "inventory", question], stdout=subprocess.PIPE, text=True, check=False
    )
    if answer.returncode:
        sys.exit("the operators cannot be read; is the stack up?")
    return answer.stdout.strip() or sys.exit(f"there is no operator {slug}; make it on the page Operators first")


def add_admin(slug):
    username = f"admin.{slug}"
    known = logins()
    tenant = tenant_of(slug)
    admin = Admin()
    if admin.find(username):
        sys.exit(f"{username} exists already, scripts/passwords.sh prints the login")
    known.setdefault(username, new_login("tenant_admin") | {"role": "tenant_admin"})
    admin.give_role(admin.create((username, "Admin", slug, "tenant_admin", tenant), known[username]), "tenant_admin")
    keep(known)
    print(f"{username} can sign in, scripts/passwords.sh prints the login")


def one_time_code(seed):
    digest = hmac.new(seed.encode(), struct.pack(">Q", int(time.time()) // 30), hashlib.sha1).digest()
    start = digest[-1] & 15
    return f"{(struct.unpack('>I', digest[start:start + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def show():
    known = logins()
    if not known:
        sys.exit("there are no logins yet; start the stack first: scripts/up.sh core")
    print(f"{'login':<15} {'role':<18} {'password':<21} {'code now':<9} key for an authenticator")
    roles = {username: role for username, _, _, role, _ in PEOPLE}
    for username, login in known.items():
        role = roles.get(username, login.get("role"))
        seed = login.get("seed")
        code = one_time_code(seed) if seed else "-"
        key = base64.b32encode(seed.encode()).decode() if seed else ""
        print(f"{username:<15} {role:<18} {login['password']:<21} {code:<9} {key}".rstrip())


COMMANDS = {"create": create, "show": show}

if __name__ == "__main__":
    match sys.argv[1:]:
        case [command] if command in COMMANDS:
            COMMANDS[command]()
        case ["admin", operator]:
            add_admin(operator)
        case _:
            sys.exit("usage: scripts/people.py create|show|admin <short name of the operator>")
