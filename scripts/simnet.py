import json
import os
import pathlib
import sys
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
SECRETS = pathlib.Path(os.environ.get("FAULTLINE_SECRETS_DIR", ROOT / "secrets"))
SERVER = os.environ.get("FAULTLINE_SIMNET", "http://127.0.0.1:21140")
DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))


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
