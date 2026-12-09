"""N2(b) follow-up: which resumptions are allowed, and can a new session be seeded with history?
- MINIMAL session -> resume with explicit thinkingLevel MINIMAL
- LOW session -> resume with HIGH (same "thinking mode"?)
- New LOW session seeded via historyConfig.initialHistoryInClientContent + clientContent turns."""
import asyncio
import json

from common import MODEL, dump, live_connect, log, out_path, recv_until
from b_thinking_level import handles, setup, transcript, turn, usage  # noqa: E402  (module guards main)


async def session_then_resume(level_a, level_b):
    ws, first = await live_connect(setup(thinking=level_a))
    msgs, closed = await turn(ws, "Remember the code word ORCHID. Just say okay.")
    hs = handles(msgs)
    await ws.close()
    if not hs:
        return {"from": level_a, "to": level_b, "error": "no handle"}
    try:
        ws, first = await live_connect(setup(thinking=level_b, handle=hs[-1]))
    except Exception as e:  # noqa: BLE001
        return {"from": level_a, "to": level_b, "resumed": False, "reason": str(e)[:200]}
    msgs, closed = await turn(ws, "What was the code word?", 60)
    await ws.close()
    return {"from": level_a, "to": level_b, "resumed": "setupComplete" in first, "transcript": transcript(msgs),
            "remembered": "orchid" in transcript(msgs).lower()}


async def seeded(level):
    s = setup(thinking=level)
    s["historyConfig"] = {"initialHistoryInClientContent": True}
    ws, first = await live_connect(s)
    history = [{"role": "user", "parts": [{"text": "Remember the code word HERON."}]},
               {"role": "model", "parts": [{"text": "Okay, I'll remember HERON."}]}]
    await ws.send(json.dumps({"clientContent": {"turns": history, "turnComplete": False}}))
    msgs, closed = await turn(ws, "What was the code word? Also, how many r's are in strawberry?", 60)
    u = usage(msgs)
    await ws.close()
    return {"level": level, "setup": first, "closed": closed, "transcript": transcript(msgs),
            "remembered": "heron" in transcript(msgs).lower(),
            "thoughtsTokens": sum(x.get("thoughtsTokenCount", 0) for x in u),
            "interactionStatus": [m["serverContent"]["interactionStatus"] for m in msgs if "interactionStatus" in m.get("serverContent", {})]}


async def main():
    res = {"resume": [], "seeded": []}
    for a, b in [(None, "MINIMAL"), ("LOW", "HIGH"), ("LOW", "LOW")]:
        r = await session_then_resume(a, b)
        log("resume", dump(r, 600))
        res["resume"].append(r)
    for level in ["LOW"]:
        r = await seeded(level)
        log("seeded", dump(r, 800))
        res["seeded"].append(r)
    out_path("b2_thinking_resume.json").write_text(json.dumps(res, indent=2, ensure_ascii=False))


asyncio.run(main())
