"""Probes the Gemini key: models list (bidi-capable live models) and a tiny generateContent call.
Prints only status codes, model names and error messages (redacted)."""
import httpx

from common import REST, key, log

h = {"x-goog-api-key": key("gemini")}
r = httpx.get(f"{REST}/models", headers=h, params={"pageSize": 1000}, timeout=30)
log("models status", r.status_code)
if r.status_code == 200:
    ms = r.json().get("models", [])
    log("models:", len(ms))
    log("bidi:", [m["name"] for m in ms if "bidiGenerateContent" in m.get("supportedGenerationMethods", [])])
else:
    log(r.text[:500])
for model in ["gemini-flash-lite-latest", "gemini-flash-latest"]:
    r = httpx.post(f"{REST}/models/{model}:generateContent", headers=h, timeout=60,
                   json={"contents": [{"parts": [{"text": "Say ok."}]}]})
    log(model, "generateContent status", r.status_code, r.text[:300] if r.status_code != 200 else "")
