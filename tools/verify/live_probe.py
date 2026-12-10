"""Minimal Live connect per model: reports setupComplete or the close reason."""
import asyncio
import sys

from common import live_connect, log, dump


async def main():
    for model in sys.argv[1:]:
        try:
            ws, first = await live_connect({"model": f"models/{model}", "generationConfig": {"responseModalities": ["AUDIO"]}})
            log(model, "->", dump(first, 300))
            await ws.close()
        except Exception as e:  # noqa: BLE001
            log(model, "-> FAIL", type(e).__name__, str(e)[:300])


asyncio.run(main())
