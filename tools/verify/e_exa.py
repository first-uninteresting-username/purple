"""N2(e): Exa latencies and cost fields.
- /search type lite (5 runs, highlights) and type auto (2 runs): wall latency, searchTime, costDollars
- /contents for one URL (text, maxCharacters) : latency, statuses, costDollars
- Agent POST /agent/runs effort minimal, streamed via SSE: time to created / completed, costDollars,
  usage, output shape. Records only shapes, numbers and short snippets."""
import json
import statistics
import time

import httpx

from common import Timer, dump, key, log, out_path

BASE = "https://api.exa.ai"
H = {"x-api-key": key("exa"), "Content-Type": "application/json"}
res = {}
c = httpx.Client(timeout=120, headers=H)
c.post(f"{BASE}/search", json={"query": "warmup", "type": "lite", "numResults": 1})  # TLS warmup, not measured


def search(kind, query, n=5):
    with Timer() as t:
        r = c.post(f"{BASE}/search", json={"query": query, "type": kind, "numResults": n, "contents": {"highlights": True}})
    b = r.json()
    return {"status": r.status_code, "ms": round(t.ms), "searchTime": b.get("searchTime"), "costDollars": b.get("costDollars"),
            "n": len(b.get("results", [])), "resultKeys": sorted(b.get("results", [{}])[0].keys()) if b.get("results") else None,
            "topKeys": sorted(b.keys()), "error": None if r.status_code == 200 else r.text[:300]}


queries = ["weather in Warsaw tomorrow", "latest Android 17 features", "who is the CEO of Mozilla",
           "best ramen in Kraków", "Material 3 Expressive shapes"]
for kind, qs in [("lite", queries), ("auto", queries[:2])]:
    runs = [search(kind, q) for q in qs]
    for r in runs:
        log(kind, dump(r, 500))
    ok = [r["ms"] for r in runs if r["status"] == 200]
    res[f"search_{kind}"] = {"runs": runs, "medianMs": statistics.median(ok) if ok else None}

with Timer() as t:
    r = c.post(f"{BASE}/contents", json={"urls": ["https://en.wikipedia.org/wiki/GrapheneOS"], "text": {"maxCharacters": 4000}})
b = r.json()
res["contents"] = {"status": r.status_code, "ms": round(t.ms), "statuses": b.get("statuses"), "costDollars": b.get("costDollars"),
                   "textChars": len((b.get("results") or [{}])[0].get("text", "")), "topKeys": sorted(b.keys())}
log("contents", dump(res["contents"], 800))

# Agent run, streamed
events = []
t0 = time.perf_counter()
completed = None
with c.stream("POST", f"{BASE}/agent/runs", headers={"Accept": "text/event-stream"},
              json={"query": "What is the current stable version of the Kotlin programming language and when was it released?",
                    "effort": "minimal"}) as r:
    log("agent status", r.status_code)
    if r.status_code != 200:
        r.read()
        res["agent"] = {"status": r.status_code, "error": r.text[:500]}
    else:
        ev = None
        for line in r.iter_lines():
            if line.startswith("event:"):
                ev = line[6:].strip()
            elif line.startswith("data:") and ev:
                ms = round((time.perf_counter() - t0) * 1000)
                data = json.loads(line[5:].strip())
                events.append({"event": ev, "ms": ms})
                if ev in ("agent_run.completed", "agent_run.failed", "agent_run.cancelled"):
                    completed = data
                    break
if completed is not None:
    res["agent"] = {"events": [e for e in events if not e["event"].endswith("delta")][:40],
                    "eventTypes": sorted({e["event"] for e in events}),
                    "totalMs": events[-1]["ms"], "status": completed.get("status"), "stopReason": completed.get("stopReason"),
                    "costDollars": completed.get("costDollars"), "usage": completed.get("usage"),
                    "outputText": (completed.get("output") or {}).get("text", "")[:300],
                    "groundingCount": len((completed.get("output") or {}).get("grounding") or []),
                    "runKeys": sorted(completed.keys()), "error": completed.get("error")}
log("agent", dump(res.get("agent"), 2500))
out_path("e_exa.json").write_text(json.dumps(res, indent=2, ensure_ascii=False))
