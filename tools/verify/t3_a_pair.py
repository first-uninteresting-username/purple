"""D2(a) step 1: pairing link → bearer token → REST + /ws push. Records shapes to out/ (local only)."""
import asyncio
import json

import websockets

from t3_common import exchange, http, log, mint_pairing_token, origin, out_path, redact, revoke_own_sessions


async def ws_probe(bearer: str):
    url = origin().replace("http", "ws", 1) + "/ws?orchestrationProtocol=2"
    frames = []
    async with websockets.connect(url, additional_headers={"authorization": f"Bearer {bearer}"}, max_size=None) as ws:
        await ws.send(json.dumps({"_tag": "Request", "id": "1", "tag": "orchestration.subscribeShell",
                                  "payload": {"requestCompletionMarker": True}, "headers": []}))
        try:
            while len(frames) < 12:
                raw = await asyncio.wait_for(ws.recv(), 6)
                m = json.loads(raw)
                frames.append(m)
                if m.get("_tag") == "Chunk":
                    await ws.send(json.dumps({"_tag": "Ack", "requestId": m["requestId"]}))
                if m.get("_tag") == "Ping":
                    await ws.send(json.dumps({"_tag": "Pong"}))
        except asyncio.TimeoutError:
            pass
        await ws.send(json.dumps({"_tag": "Interrupt", "requestId": "1", "interruptors": []}))
    return frames


def shape(v, depth=0):
    """Type skeleton of a JSON value (keys and types, first array element), no user content."""
    if isinstance(v, dict):
        return {k: shape(x, depth + 1) for k, x in v.items()} if depth < 7 else "{…}"
    if isinstance(v, list):
        return [shape(v[0], depth + 1), f"×{len(v)}"] if v else []
    if isinstance(v, str):
        return "str" if len(v) > 40 or "/" in v else f"str:{v}" if v.isidentifier() or "." in v or "-" in v else "str"
    return type(v).__name__


def main():
    url, token = mint_pairing_token()
    log("pairing url form:", redact(url).replace("<redacted>", "<url>"))
    try:
        tok = exchange(token)
        log("token_type", tok["token_type"], "expires_in", tok["expires_in"], "scope", tok["scope"])
        status, again = http("POST", "/oauth/token", form={
            "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange", "subject_token": token,
            "subject_token_type": "urn:t3:params:oauth:token-type:environment-bootstrap",
            "requested_token_type": "urn:ietf:params:oauth:token-type:access_token"})
        log("second exchange of the same pairing token:", status, again)
        bearer = tok["access_token"]
        for path in ["/.well-known/t3/environment", "/api/auth/session", "/api/orchestration/shell"]:
            status, body = http("GET", path, bearer=bearer)
            log(path, status)
            out_path("t3_a" + path.replace("/", "_") + ".json").write_text(redact(json.dumps(body, indent=1)))
            out_path("t3_a" + path.replace("/", "_") + ".shape.json").write_text(json.dumps(shape(body), indent=1))
        status, body = http("GET", "/api/orchestration/shell", bearer="bogus")
        log("bad bearer:", status, body)
        frames = asyncio.run(ws_probe(bearer))
        log("ws frames:", [(f.get("_tag"), (f.get("values") or [{}])[0].get("kind") if f.get("_tag") == "Chunk" else None) for f in frames])
        out_path("t3_a_ws_frames.json").write_text(redact(json.dumps(frames, indent=1)))
        out_path("t3_a_ws_frames.shape.json").write_text(json.dumps(shape(frames), indent=1))
    finally:
        log("revoked sessions:", revoke_own_sessions())


main()
