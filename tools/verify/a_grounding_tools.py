"""N2(a): can gemini-4-live combine Google Search grounding with function tools in one session?

Opens one session with tools [googleSearch, functionDeclarations], asks a question that needs a
web fact and a call to our function, and records whether setup succeeds, whether groundingMetadata
arrives and whether the function is called."""
import asyncio
import json
import sys

from common import MODEL, dump, live_connect, log, out_path, recv_until, summarize

FUNC = {
    "name": "get_device_battery",
    "description": "Returns the phone's battery level in percent.",
    "parameters": {"type": "OBJECT", "properties": {}},
    "behavior": "BLOCKING",
}


def setup(tools):
    return {
        "model": f"models/{MODEL}",
        "generationConfig": {"responseModalities": ["AUDIO"]},
        "outputAudioTranscription": {},
        "inputAudioTranscription": {},
        "tools": tools,
    }


async def ask(ws, text):
    await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": True}}))


async def run_case(name, tools, prompt, answer_tool=True):
    log(f"\n=== {name}")
    result = {"case": name}
    try:
        ws, first = await live_connect(setup(tools))
    except Exception as e:  # noqa: BLE001
        log("connect failed:", type(e).__name__, e)
        result["error"] = f"{type(e).__name__}: {e}"
        return result
    log("first:", dump(first, 400))
    result["setupComplete"] = "setupComplete" in first
    if not result["setupComplete"]:
        return result
    await ask(ws, prompt)
    all_msgs = []
    tool_called = False
    for _ in range(4):
        msgs, closed = await recv_until(ws, lambda m: "toolCall" in m or m.get("serverContent", {}).get("turnComplete"), 45)
        all_msgs += msgs
        if closed:
            result["closed"] = closed
            break
        last = msgs[-1]
        if "toolCall" in last:
            tool_called = True
            calls = last["toolCall"]["functionCalls"]
            log("toolCall:", dump(calls))
            if answer_tool:
                await ws.send(json.dumps({"toolResponse": {"functionResponses": [
                    {"id": c["id"], "name": c["name"], "response": {"result": {"battery_percent": 73}}} for c in calls]}}))
            continue
        break
    for line in summarize(all_msgs):
        log(" ", line)
    result["toolCalled"] = tool_called
    result["grounding"] = any("groundingMetadata" in m.get("serverContent", {}) for m in all_msgs)
    result["searchQueries"] = [q for m in all_msgs for q in m.get("serverContent", {}).get("groundingMetadata", {}).get("webSearchQueries", [])]
    result["transcript"] = "".join(m.get("serverContent", {}).get("outputTranscription", {}).get("text", "") for m in all_msgs)[:400]
    await ws.close()
    return result


async def main():
    prompt = ("Two things: first search the web for who won the most recent Formula 1 drivers' championship, "
              "then check my phone's battery level with your tool. Answer both briefly.")
    results = [
        await run_case("googleSearch + functionDeclarations", [{"googleSearch": {}}, {"functionDeclarations": [FUNC]}], prompt),
        await run_case("googleSearch only", [{"googleSearch": {}}], "Search the web: who won the most recent Formula 1 drivers' championship? One sentence."),
    ]
    out_path("a_grounding_tools.json").write_text(json.dumps(results, indent=2, ensure_ascii=False))
    log("\nRESULT", dump(results, 4000))


asyncio.run(main())
