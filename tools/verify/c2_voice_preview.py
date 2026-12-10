"""N2(c) follow-up: generate a voice preview on demand with a short Live session using a voice id
from the voices API. Measures time to first audio chunk and total audio length."""
import asyncio
import base64
import json
import time

from common import MODEL, dump, live_connect, log, out_path, recv_until


async def preview(voice):
    s = {"model": f"models/{MODEL}", "generationConfig": {"responseModalities": ["AUDIO"], "speechConfig": {
        "voiceConfig": {"prebuiltVoiceConfig": {"voiceName": voice}}}},
         "systemInstruction": {"parts": [{"text": "Read the user's text aloud exactly, nothing else."}]}}
    t0 = time.perf_counter()
    try:
        ws, first = await live_connect(s)
    except Exception as e:  # noqa: BLE001
        return {"voice": voice, "error": str(e)[:200]}
    t_setup = time.perf_counter() - t0
    await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": "Hi, I'm Purple. How can I help?"}]}], "turnComplete": True}}))
    t1 = time.perf_counter()
    first_audio, nbytes, mime = None, 0, None
    msgs, closed = await recv_until(ws, lambda m: m.get("serverContent", {}).get("turnComplete"), 30)
    # recv_until doesn't timestamp; re-derive first audio by streaming instead would be nicer; approximate:
    for m in msgs:
        for p in m.get("serverContent", {}).get("modelTurn", {}).get("parts", []):
            if "inlineData" in p:
                nbytes += len(base64.b64decode(p["inlineData"]["data"]))
                mime = p["inlineData"].get("mimeType")
    total = time.perf_counter() - t1
    await ws.close()
    return {"voice": voice, "setupMs": round(t_setup * 1000), "turnMs": round(total * 1000), "audioBytes": nbytes,
            "mime": mime, "audioSeconds": round(nbytes / 2 / 24000, 2), "closed": closed}


async def main():
    res = [await preview(v) for v in ["achird", "Achird", "Puck"]]
    for r in res:
        log(dump(r))
    out_path("c2_voice_preview.json").write_text(json.dumps(res, indent=2))


asyncio.run(main())
