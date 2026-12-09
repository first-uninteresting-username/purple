"""Setup-only probe of tool combinations on the Live model (no prompts sent)."""
import asyncio

from common import MODEL, dump, live_connect, log

F = {"functionDeclarations": [{"name": "get_device_battery", "description": "Battery level.", "parameters": {"type": "OBJECT", "properties": {}}}]}
CASES = {"functions only": [F], "googleSearch only": [{"googleSearch": {}}], "both": [{"googleSearch": {}}, F],
         "both in one Tool": [{"googleSearch": {}, **F}]}


async def main():
    for name, tools in CASES.items():
        try:
            ws, first = await live_connect({"model": f"models/{MODEL}", "generationConfig": {"responseModalities": ["AUDIO"]}, "tools": tools})
            log(name, "->", dump(first, 300))
            await ws.close()
        except Exception as e:  # noqa: BLE001
            log(name, "-> FAIL", type(e).__name__, str(e)[:200])


asyncio.run(main())
