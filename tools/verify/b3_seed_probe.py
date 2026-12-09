"""N2(b) follow-up 2: seeding a fresh session with prior history (for MINIMAL -> thinking escalation)."""
import asyncio
import json

from common import dump, live_connect, log, out_path, recv_until
from b_thinking_level import setup, transcript, usage

HISTORY = [{"role": "user", "parts": [{"text": "Remember the code word HERON."}]},
           {"role": "model", "parts": [{"text": "Okay, I'll remember HERON."}]}]
Q = "What was the code word?"


async def variant(name, level, history_flag, ask_via):
    s = setup(thinking=level)
    if history_flag:
        s["historyConfig"] = {"initialHistoryInClientContent": True}
    ws, first = await live_connect(s)
    await ws.send(json.dumps({"clientContent": {"turns": HISTORY, "turnComplete": False}}))
    if ask_via == "clientContent":
        await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": Q}]}], "turnComplete": True}}))
    else:
        await ws.send(json.dumps({"realtimeInput": {"text": Q}}))
    msgs, closed = await recv_until(ws, lambda m: m.get("serverContent", {}).get("turnComplete"), 40)
    try:
        await ws.close()
    except Exception:  # noqa: BLE001
        pass
    r = {"name": name, "closed": closed, "transcript": transcript(msgs), "remembered": "heron" in transcript(msgs).lower(),
         "nMsgs": len(msgs)}
    log(dump(r, 500))
    return r


async def main():
    res = [
        await variant("MINIMAL historyConfig + clientContent", None, True, "clientContent"),
        await variant("LOW historyConfig + realtimeInput.text", "LOW", True, "realtimeInput"),
        await variant("LOW no historyConfig + clientContent", "LOW", False, "clientContent"),
        await variant("LOW no historyConfig + realtimeInput.text", "LOW", False, "realtimeInput"),
    ]
    out_path("b3_seed_probe.json").write_text(json.dumps(res, indent=2, ensure_ascii=False))


asyncio.run(main())
