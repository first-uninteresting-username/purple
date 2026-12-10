"""Helpers for the T3 Code verify scripts (D2). Talks only to the local T3 Code server.

Pairing tokens and bearer tokens stay in this process: they are never printed or written, and
every session the scripts open is revoked at the end (`t3 auth session revoke`)."""
import json
import os
import pathlib
import re
import subprocess
import urllib.parse
import urllib.request

BASE_DIR = os.path.expanduser(os.environ.get("T3_BASE_DIR", "~/.t3"))
LABEL = "purple-verify"
_SECRETS: list[str] = []


def redact(text: str) -> str:
    for s in _SECRETS:
        text = text.replace(s, "<redacted>")
    return text


def log(*parts) -> None:
    print(redact(" ".join(str(p) for p in parts)), flush=True)


def origin() -> str:
    state = json.loads(pathlib.Path(BASE_DIR, "userdata", "server-runtime.json").read_text())
    return state["origin"]


def mint_pairing_token(scopes=("orchestration:read", "orchestration:operate")) -> tuple[str, str]:
    """`t3 pair` → (pairing URL, token). Neither is printed."""
    args = ["t3", "pair", "--base-dir", BASE_DIR, "--ttl", "5m", "--label", LABEL]
    for s in scopes:
        args += ["--scope", s]
    out = subprocess.run(args, capture_output=True, text=True, check=True).stdout
    token = re.search(r"^\s*Token:\s*(\S+)", out, re.M).group(1)
    url = re.search(r"^\s*Pairing URL:\s*(\S+)", out, re.M).group(1)
    _SECRETS.extend([token, url])
    return url, token


def http(method: str, path: str, *, bearer: str | None = None, form: dict | None = None, body: dict | None = None):
    headers = {"accept": "application/json"}
    data = None
    if bearer:
        headers["authorization"] = f"Bearer {bearer}"
    if form is not None:
        data = urllib.parse.urlencode(form).encode()
        headers["content-type"] = "application/x-www-form-urlencoded"
    elif body is not None:
        data = json.dumps(body).encode()
        headers["content-type"] = "application/json"
    req = urllib.request.Request(origin() + path, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except Exception:  # noqa: BLE001
            return e.code, raw.decode(errors="replace")[:500]


def exchange(token: str) -> dict:
    status, res = http("POST", "/oauth/token", form={
        "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange",
        "subject_token": token,
        "subject_token_type": "urn:t3:params:oauth:token-type:environment-bootstrap",
        "requested_token_type": "urn:ietf:params:oauth:token-type:access_token",
        "client_label": LABEL,
        "client_device_type": "mobile",
        "client_os": "Android",
    })
    assert status == 200, (status, res)
    _SECRETS.append(res["access_token"])
    return res


def revoke_own_sessions() -> int:
    """Revokes every session labelled LABEL; returns how many."""
    out = subprocess.run(["t3", "auth", "session", "list", "--base-dir", BASE_DIR, "--json"],
                         capture_output=True, text=True, check=True).stdout
    data = json.loads(out)
    sessions = data if isinstance(data, list) else data.get("sessions", [])
    n = 0
    for s in sessions:
        client = s.get("client") or {}
        if client.get("label") == LABEL or s.get("label") == LABEL:
            subprocess.run(["t3", "auth", "session", "revoke", "--base-dir", BASE_DIR, s["sessionId"]],
                           capture_output=True, text=True, check=True)
            n += 1
    return n


def out_path(name: str) -> pathlib.Path:
    p = pathlib.Path(__file__).parent / "out"
    p.mkdir(exist_ok=True)
    return p / name
