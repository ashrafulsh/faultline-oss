#!/usr/bin/env python3
import argparse
import datetime
import json
import re
import subprocess
import sys

sys.dont_write_bytecode = True
from people import token

PLACES = {"intake": ("10.211.6.20", 21107), "inventory": ("127.0.0.1", 21103), "fault": ("127.0.0.1", 21104)}

def moment(text):
    try:
        known = datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))
    except ValueError:
        raise argparse.ArgumentTypeError(f"is no time such as 2027-01-16T09:00:00Z: {text}") from None
    return known.astimezone(datetime.timezone.utc).isoformat().replace("+00:00", "Z")


def topic(text):
    if not re.fullmatch(r"([a-z]+)\.[a-z-]+\.v\d+\.dlt\.[a-z-]+", text) or text.split(".")[0] not in PLACES:
        raise argparse.ArgumentTypeError(f"is no dead letter topic of {', '.join(PLACES)}: {text}")
    return text


wanted = argparse.ArgumentParser(description="Send dead letters of the last 7 days to their topic again. Nothing is done twice.")
wanted.add_argument("topic", type=topic, help="such as intake.raw-event.v1.dlt.fault-normaliser")
wanted.add_argument("start", type=moment, metavar="from", help="set aside at this time or later")
wanted.add_argument("end", type=moment, metavar="to", help="and before this time")
wanted.add_argument("--limit", type=int, default=1000, help="stop after so many, 1 to 1000")
wanted.add_argument("--tenant", help="only the letters of this operator (id)")
given = wanted.parse_args()

service = given.topic.split(".")[0]
address, port = PLACES[service]
wish = {"topic": given.topic, "from": given.start, "to": given.end, "limit": given.limit, "tenantId": given.tenant}
body = json.dumps(wish)
request = f"""POST /internal/v1/dead-letters/replay HTTP/1.0
Host: {address}
Authorization: Bearer {token("faultline-replay", "keycloak_replay_client")}
Content-Type: application/json
Content-Length: {len(body)}

{body}"""
call = subprocess.run(
    ["docker", "exec", "-i", f"faultline-oss-{service}-1", "nc", "-w", "60", address, str(port)],
    input=request.replace("\n", "\r\n"),
    text=True,
    capture_output=True,
    check=False,
)
head, _, content = call.stdout.replace("\r\n", "\n").partition("\n\n")
if call.returncode or " 200" not in head.partition("\n")[0]:
    sys.exit(f"{service} did not do it: {call.stderr.strip()} {head.partition(chr(10))[0]} {content}")
result = json.loads(content)
print(f"{result['replayed']} sent again, {result['skipped']} are too old or cannot be read")
if result["next"]:
    print(f"there are more, go on from {result['next']}")
