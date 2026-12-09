"""N2(c): does GET /v1beta/voices return preview/sample audio? Records the response shape, counts,
and the fields of the first entries (no secrets in responses; output still redacted)."""
import json
from collections import Counter

import httpx

from common import REST, dump, key, log, out_path

h = {"x-goog-api-key": key("gemini")}
res = {}
for params in [{"type": "prebuilt"}, {}]:
    voices, token, pages, status = [], None, 0, None
    while True:
        q = dict(params, pageSize=1000)
        if token:
            q["pageToken"] = token
        r = httpx.get(f"{REST}/voices", headers=h, params=q, timeout=60)
        status = r.status_code
        if r.status_code != 200:
            log("voices", params, r.status_code, r.text[:400])
            break
        body = r.json()
        pages += 1
        voices += body.get("voices", [])
        token = body.get("next_page_token") or body.get("nextPageToken")
        if pages == 1:
            log("top-level keys:", sorted(body.keys()))
        if not token or pages > 50:
            break
    keys = Counter(k for v in voices for k in v.keys())
    log(f"voices {params}: status={status} n={len(voices)} pages={pages} fieldCounts={dict(keys)}")
    for v in voices[:3]:
        log("  sample:", dump(v, 800))
    audioish = [k for k in keys if any(s in k.lower() for s in ("audio", "sample", "preview", "uri", "url"))]
    res[json.dumps(params)] = {"status": status, "count": len(voices), "fieldCounts": dict(keys), "first": voices[:3],
                               "audioLikeFields": audioish}
out_path("c_voices.json").write_text(json.dumps(res, indent=2, ensure_ascii=False))
