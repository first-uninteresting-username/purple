"""How does the Live endpoint fail? Bad key, unknown model, malformed setup. Prints status/close codes."""
import asyncio
import json

import websockets

from common import LIVE_URL, key, log


async def attempt(name, api_key, setup):
    try:
        ws = await websockets.connect(LIVE_URL, additional_headers={"x-goog-api-key": api_key}, open_timeout=20)
        await ws.send(json.dumps({"setup": setup}))
        msg = await asyncio.wait_for(ws.recv(), 20)
        log(name, "->", msg[:200])
        await ws.close()
    except websockets.InvalidStatus as e:
        log(name, "-> HTTP", e.response.status_code, e.response.body[:200] if e.response.body else b"")
    except websockets.ConnectionClosed as e:
        log(name, "-> closed", e.rcvd.code if e.rcvd else None, (e.rcvd.reason if e.rcvd else "")[:200])


async def main():
    good = key("gemini")
    await attempt("bad key", "AIzaSyInvalidInvalidInvalidInvalid000", {"model": "models/gemini-4-live"})
    await attempt("unknown model", good, {"model": "models/gemini-does-not-exist"})
    await attempt("non-live model", good, {"model": "models/gemini-flash-latest"})
    await attempt("bad field", good, {"model": "models/gemini-4-live", "bogus": 1})


asyncio.run(main())
