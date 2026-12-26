#!/usr/bin/env python3
import json
import os
import pathlib
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
SECRETS = pathlib.Path(os.environ.get("FAULTLINE_SECRETS_DIR", ROOT / "secrets"))
SERVER = os.environ.get("FAULTLINE_SIMNET", "http://127.0.0.1:21140")
DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))
STANDARD_TRAPS = ("coldStart", "linkDown", "linkUp")
USAGE = """usage: scripts/sim.sh <command>
  run <scenario> [--speed <factor>]     play a story, print the id of the run
  state|truth|stop <run>                look at a run, read what truly happened, end it
  counters                              what was sent, per scenario and channel
  trap <element> coldStart
  trap <element> linkDown|linkUp [<port>]
  trap <element> <alarm code> [clear]
  syslog <element> <text>
  ves <element> <condition> [clear]
  mute|unmute <element>
  reset                                 stop every run and forget every fault
  up [--drift]                          start the simulator again, with or without the 12 differences"""


def ask(method, path, step=None):
    data = json.dumps(step).encode() if step else None
    token = (SECRETS / "simnet_token").read_text(encoding="utf-8")
    request = urllib.request.Request(SERVER + path, data=data, headers={"X-Simnet-Token": token}, method=method)
    try:
        with DIRECT.open(request, timeout=30) as answer:
            return answer.read().decode()
    except urllib.error.HTTPError as refused:
        sys.exit(f"the simulator refused: {json.loads(refused.read())['error']}")
    except OSError as away:
        sys.exit(f"the simulator does not answer at {SERVER}: {away}")


def play(element, **step):
    print(json.loads(ask("POST", "/steps", {"at": "0s", "element": element, **step}))["runId"])


def quoted(part):
    return urllib.parse.quote(part, safe="")


def start(drift):
    compose = ["docker", "compose", "--project-name", "faultline-oss", "--env-file", "deploy/compose/images.txt", "--file", "deploy/compose/compose.yaml", "--profile", "full"]
    changed = os.environ | {"SIMNET_DRIFT": str(drift).lower()}
    subprocess.run([*compose, "up", "--detach", "--no-deps", "--force-recreate", "--wait", "simnet"], cwd=ROOT, env=changed, check=True)


match sys.argv[1:]:
    case ["run", scenario]:
        print(json.loads(ask("POST", f"/scenarios/{quoted(scenario)}/runs"))["runId"])
    case ["run", scenario, "--speed", speed]:
        print(json.loads(ask("POST", f"/scenarios/{quoted(scenario)}/runs?speed={quoted(speed)}"))["runId"])
    case ["state", run]:
        print(ask("GET", f"/runs/{quoted(run)}"))
    case ["truth", run]:
        print(ask("GET", f"/runs/{quoted(run)}/truth"), end="")
    case ["stop", run]:
        ask("DELETE", f"/runs/{quoted(run)}")
    case ["counters"]:
        for line in json.loads(ask("GET", "/counters")):
            print(line["scenario"], line["channel"], line["kind"], line["sent"])
    case ["trap", element, "coldStart"]:
        play(element, emit="coldStart")
    case ["trap", element, ("linkDown" | "linkUp") as kind]:
        play(element, emit=kind)
    case ["trap", element, ("linkDown" | "linkUp") as kind, port] if port.isdecimal():
        play(element, emit=kind, port=int(port))
    case ["trap", element, code] if code not in STANDARD_TRAPS:
        play(element, emit="raise", code=code)
    case ["trap", element, code, "clear"] if code not in STANDARD_TRAPS:
        play(element, emit="clear", code=code, severity="cleared")
    case ["syslog", element, text]:
        play(element, emit="syslog", text=text)
    case ["ves", element, condition]:
        play(element, emit="ves", code=condition)
    case ["ves", element, condition, "clear"]:
        play(element, emit="ves", code=condition, severity="cleared")
    case ["mute", element]:
        ask("POST", f"/elements/{quoted(element)}/mute")
    case ["unmute", element]:
        ask("DELETE", f"/elements/{quoted(element)}/mute")
    case ["reset"]:
        ask("POST", "/reset")
    case ["up"]:
        start(False)
    case ["up", "--drift"]:
        start(True)
    case _:
        print(USAGE, file=sys.stderr)
        sys.exit(64)
