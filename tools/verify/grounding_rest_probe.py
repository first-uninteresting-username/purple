"""Does Google Search grounding work for this key outside Live (REST generateContent)?"""
import httpx

from common import REST, key, log

h = {"x-goog-api-key": key("gemini")}
for model in ["gemini-flash-latest", "gemini-flash-lite-latest"]:
    r = httpx.post(f"{REST}/models/{model}:generateContent", headers=h, timeout=60,
                   json={"contents": [{"parts": [{"text": "Who won the most recent F1 drivers' title? One line."}]}],
                         "tools": [{"googleSearch": {}}]})
    gm = r.json().get("candidates", [{}])[0].get("groundingMetadata") if r.status_code == 200 else None
    log(model, r.status_code, (str(r.json()["error"].get("details"))[:900] if r.status_code != 200 else f"grounded={gm is not None}"))
