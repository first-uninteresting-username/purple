"""Records a real Live session's server messages as a replay fixture for :core:live tests.
Audio payloads are cut to 480 bytes (10 ms) to keep fixtures small. Output: JSONL, one server
message per line, with "#client" lines marking what the client sent before each block."""
import asyncio
import base64
import json
import pathlib

from common import MODEL, live_connect, log, recv_until

OUT = pathlib.Path(__file__).parents[2] / "core/live/src/test/resources/fixtures/tool_call_session.jsonl"
FUNC = {"name": "get_device_battery", "description": "Returns the phone's battery level in percent.",
        "parameters": {"type": "OBJECT", "properties": {}}, "behavior": "BLOCKING"}


def shrink(m):
    for p in m.get("serverContent", {}).get("modelTurn", {}).get("parts", []):
        if "inlineData" in p:
            raw = base64.b64decode(p["inlineData"]["data"])[:480]
            p["inlineData"]["data"] = base64.b64encode(raw).decode()
    return m


async def main():
    setup = {"model": f"models/{MODEL}", "generationConfig": {"responseModalities": ["AUDIO"]},
             "inputAudioTranscription": {}, "outputAudioTranscription": {}, "sessionResumption": {},
             "contextWindowCompression": {"slidingWindow": {}}, "tools": [{"functionDeclarations": [FUNC]}]}
    ws, first = await live_connect(setup)
    lines = [json.dumps({"#client": "setup"}), json.dumps(first)]
    await ws.send(json.dumps({"realtimeInput": {"text": "What's my battery level? Use the tool."}}))
    lines.append(json.dumps({"#client": "realtimeInput.text"}))
    msgs, _ = await recv_until(ws, lambda m: "toolCall" in m or m.get("serverContent", {}).get("turnComplete"), 40)
    lines += [json.dumps(shrink(m)) for m in msgs]
    call = next((m["toolCall"]["functionCalls"][0] for m in msgs if "toolCall" in m), None)
    if call:
        await ws.send(json.dumps({"toolResponse": {"functionResponses": [{"id": call["id"], "name": call["name"], "response": {"battery_percent": 73}}]}}))
        lines.append(json.dumps({"#client": "toolResponse"}))
        msgs, _ = await recv_until(ws, lambda m: m.get("serverContent", {}).get("turnComplete"), 40)
        # include trailing sessionResumptionUpdate if quick
        more, _ = await recv_until(ws, lambda m: "sessionResumptionUpdate" in m, 3)
        lines += [json.dumps(shrink(m)) for m in msgs + more]
    await ws.close()
    OUT.write_text("\n".join(lines) + "\n")
    log("wrote", OUT, len(lines), "lines")


asyncio.run(main())
