"""Is Live usageMetadata per turn or cumulative? Two short text turns; print every usageMetadata."""
import asyncio
import json

from common import MODEL, dump, live_connect, log, out_path, recv_until


async def main():
    ws, _ = await live_connect({"model": f"models/{MODEL}", "generationConfig": {"responseModalities": ["AUDIO"]}})
    out = []
    for q in ["Say hello in three words.", "Now say goodbye in three words."]:
        await ws.send(json.dumps({"realtimeInput": {"text": q}}))
        msgs, _ = await recv_until(ws, lambda m: m.get("serverContent", {}).get("turnComplete"), 40)
        us = [m["usageMetadata"] for m in msgs if "usageMetadata" in m]
        log(q, "n_usage_msgs", len(us))
        for u in us:
            log("  ", dump(u, 700))
        out.append(us)
    await ws.close()
    out_path("usage_probe.json").write_text(json.dumps(out, indent=2))


asyncio.run(main())
