"""N2(b): can thinking_level change mid-session, or does it need a reconnect with a resumption handle?

1. Session at MINIMAL (thinkingConfig omitted) with session resumption on; one turn; keep the handle.
2. Control: contextUpdate with a new systemInstruction (documented) must be accepted.
3. contextUpdate variants carrying a thinking level; record accepted / ignored / connection closed.
4. Reconnect with the handle + thinkingLevel LOW (+ NON_BLOCKING tool); check the conversation
   survives (model remembers a fact from step 1) and thoughts tokens / interactionStatus appear."""
import asyncio
import json

from common import MODEL, dump, live_connect, log, out_path, recv_until, summarize

TOOL = {"functionDeclarations": [{"name": "get_device_battery", "description": "Battery level in percent.",
                                  "parameters": {"type": "OBJECT", "properties": {}}, "behavior": "NON_BLOCKING"}]}


def setup(thinking=None, handle=None):
    gc = {"responseModalities": ["AUDIO"]}
    if thinking:
        gc["thinkingConfig"] = {"thinkingLevel": thinking}
    s = {"model": f"models/{MODEL}", "generationConfig": gc, "outputAudioTranscription": {},
         "sessionResumption": {"handle": handle} if handle else {}, "tools": [TOOL]}
    return s


async def turn(ws, text, timeout=45):
    await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": True}}))
    msgs, closed = await recv_until(ws, lambda m: m.get("serverContent", {}).get("turnComplete"), timeout)
    return msgs, closed


def transcript(msgs):
    return "".join(m.get("serverContent", {}).get("outputTranscription", {}).get("text", "") for m in msgs)


def handles(msgs):
    return [m["sessionResumptionUpdate"].get("newHandle") for m in msgs
            if m.get("sessionResumptionUpdate", {}).get("resumable") and m["sessionResumptionUpdate"].get("newHandle")]


def usage(msgs):
    return [m["usageMetadata"] for m in msgs if "usageMetadata" in m]


async def main():
    res = {}
    ws, first = await live_connect(setup())
    log("1 setup:", dump(first, 200))
    msgs, closed = await turn(ws, "Remember this code word: PELICAN. Just say okay.")
    log("1 transcript:", transcript(msgs), "closed:", closed)
    hs = handles(msgs)
    res["step1"] = {"transcript": transcript(msgs), "gotHandle": bool(hs), "usage": usage(msgs)[-1:] }

    # 2. control: system instruction update
    await ws.send(json.dumps({"contextUpdate": {"systemInstruction": {"parts": [{"text": "Always end your answers with the word 'over'."}]}}}))
    msgs, closed = await turn(ws, "What is two plus two?")
    log("2 transcript:", transcript(msgs), "closed:", closed)
    res["step2_systemInstructionUpdate"] = {"transcript": transcript(msgs), "closed": closed}
    hs += handles(msgs)

    # 3. thinking level via contextUpdate variants
    variants = {
        "generationConfig.thinkingConfig": {"generationConfig": {"thinkingConfig": {"thinkingLevel": "HIGH"}}},
        "thinkingConfig": {"thinkingConfig": {"thinkingLevel": "HIGH"}},
    }
    res["step3"] = {}
    for name, body in variants.items():
        if closed:
            ws, first = await live_connect(setup(handle=hs[-1]))
            log("  reconnected for next variant:", dump(first, 200))
        await ws.send(json.dumps({"contextUpdate": body}))
        msgs, closed = await turn(ws, "How many r's are in the word strawberry? Answer with the number only.")
        u = usage(msgs)
        thoughts = sum(x.get("thoughtsTokenCount", 0) for x in u)
        statuses = [m["serverContent"]["interactionStatus"] for m in msgs if "interactionStatus" in m.get("serverContent", {})]
        log(f"3 {name}: closed={closed} thoughtsTokens={thoughts} interactionStatus={statuses} transcript={transcript(msgs)!r}")
        for line in summarize(msgs)[-4:]:
            log("   ", line)
        res["step3"][name] = {"closed": closed, "thoughtsTokens": thoughts, "interactionStatus": statuses, "transcript": transcript(msgs)}
        hs += handles(msgs)
    try:
        await ws.close()
    except Exception:  # noqa: BLE001
        pass

    # 4. reconnect with handle + LOW
    ws, first = await live_connect(setup(thinking="LOW", handle=hs[-1]))
    log("4 setup:", dump(first, 300))
    msgs, closed = await turn(ws, "What was the code word I asked you to remember? Then tell me how many r's are in strawberry.", 60)
    u = usage(msgs)
    thoughts = sum(x.get("thoughtsTokenCount", 0) for x in u)
    statuses = [m["serverContent"]["interactionStatus"] for m in msgs if "interactionStatus" in m.get("serverContent", {})]
    log(f"4 closed={closed} thoughtsTokens={thoughts} interactionStatus={statuses} transcript={transcript(msgs)!r}")
    res["step4_reconnectLow"] = {"setup": first, "closed": closed, "thoughtsTokens": thoughts,
                                 "interactionStatus": statuses, "transcript": transcript(msgs),
                                 "rememberedCodeWord": "pelican" in transcript(msgs).lower(), "usage": u[-1:]}
    await ws.close()
    out_path("b_thinking_level.json").write_text(json.dumps(res, indent=2, ensure_ascii=False))
    log("\nRESULT", dump(res, 5000))


if __name__ == "__main__":
    asyncio.run(main())
