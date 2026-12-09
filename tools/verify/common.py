"""Shared helpers for the N2 verify scripts. Keys never leave this process: they are sent only as
HTTP headers, and every string printed goes through `redact`."""
import json
import os
import pathlib
import sys
import time

KEYS_DIR = pathlib.Path(os.environ.get("PURPLE_KEYS_DIR", pathlib.Path.home() / "purple-night" / "keys"))
_SECRETS: list[str] = []


def key(name: str) -> str:
    value = (KEYS_DIR / f"{name}.key").read_text().strip()
    _SECRETS.append(value)
    return value


def redact(text: str) -> str:
    for s in _SECRETS:
        if s:
            text = text.replace(s, "<redacted>")
    return text


def log(*parts) -> None:
    print(redact(" ".join(str(p) for p in parts)), flush=True)


def dump(obj, limit: int = 1500) -> str:
    text = json.dumps(obj, ensure_ascii=False)
    return redact(text if len(text) <= limit else text[:limit] + "…")


def out_path(name: str) -> pathlib.Path:
    p = pathlib.Path(__file__).parent / "out"
    p.mkdir(exist_ok=True)
    return p / name


class Timer:
    def __enter__(self):
        self.t0 = time.perf_counter()
        return self

    def __exit__(self, *exc):
        self.ms = (time.perf_counter() - self.t0) * 1000


LIVE_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
REST = "https://generativelanguage.googleapis.com/v1beta"
MODEL = os.environ.get("PURPLE_LIVE_MODEL", "gemini-4-live")


async def live_connect(setup: dict):
    """Opens a Live socket (API key in the x-goog-api-key header, never the URL), sends setup and
    returns (ws, first_message)."""
    import websockets

    ws = await websockets.connect(
        LIVE_URL,
        additional_headers={"x-goog-api-key": key("gemini")},
        max_size=None,
        open_timeout=20,
    )
    await ws.send(json.dumps({"setup": setup}))
    first = json.loads(await ws.recv())
    return ws, first


async def recv_until(ws, stop, timeout: float = 30.0):
    """Collects server messages until stop(msg) is true or timeout. Returns (messages, closed_reason)."""
    import asyncio
    import websockets

    msgs = []
    deadline = time.monotonic() + timeout
    try:
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                return msgs, "timeout"
            raw = await asyncio.wait_for(ws.recv(), timeout=left)
            msg = json.loads(raw)
            msgs.append(msg)
            if stop(msg):
                return msgs, None
    except asyncio.TimeoutError:
        return msgs, "timeout"
    except websockets.ConnectionClosed as e:
        return msgs, f"closed code={e.rcvd.code if e.rcvd else None} reason={redact(e.rcvd.reason) if e.rcvd else ''}"


def summarize(msgs) -> list[str]:
    """One short line per server message: keys + interesting bits, no audio payloads."""
    lines = []
    for m in msgs:
        sc = m.get("serverContent")
        if sc:
            bits = []
            for k in ("inputTranscription", "outputTranscription"):
                if k in sc:
                    bits.append(f"{k}={sc[k].get('text', '')!r}")
            if "modelTurn" in sc:
                parts = sc["modelTurn"].get("parts", [])
                kinds = [next(iter(p.keys())) for p in parts]
                texts = [p["text"] for p in parts if "text" in p]
                bits.append(f"modelTurn parts={kinds}" + (f" text={''.join(texts)[:200]!r}" if texts else ""))
            for k in ("turnComplete", "generationComplete", "interrupted", "interactionStatus", "waitingForInput"):
                if k in sc:
                    bits.append(f"{k}={sc[k]}")
            if "groundingMetadata" in sc:
                gm = sc["groundingMetadata"]
                bits.append(f"groundingMetadata keys={sorted(gm.keys())} queries={gm.get('webSearchQueries')}")
            lines.append("serverContent " + " ".join(bits))
        else:
            lines.append(dump({k: v for k, v in m.items()}, 600))
        if "usageMetadata" in m and sc:
            lines.append("  usageMetadata " + dump(m["usageMetadata"], 600))
    return lines
