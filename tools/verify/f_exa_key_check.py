"""D1(c): what is the cheapest real Exa call that tells a valid key from an invalid one?
Probes (each with the real key and with a bogus key):
  1. GET  /api-keys            (account endpoint; may need a team/service key)
  2. POST /search  {}          (invalid body: is auth checked before validation? free if 400)
  3. POST /contents one URL, maxCharacters 1  ($0.001)
Prints status codes and the cost reported, never the key."""
import httpx

from common import dump, key, log, out_path

BASE = "https://api.exa.ai"


def probe(k: str):
    h = {"x-api-key": k, "content-type": "application/json"}
    res = {}
    with httpx.Client(timeout=20) as c:
        r = c.get(f"{BASE}/api-keys", headers=h)
        res["get_api_keys"] = {"status": r.status_code, "body": r.text[:200]}
        r = c.post(f"{BASE}/search", headers=h, json={})
        res["search_empty"] = {"status": r.status_code, "body": r.text[:300]}
        r = c.post(f"{BASE}/contents", headers=h, json={"urls": ["https://example.com"], "text": {"maxCharacters": 1}})
        body = r.json() if r.headers.get("content-type", "").startswith("application/json") else r.text[:200]
        res["contents_one"] = {"status": r.status_code, "cost": body.get("costDollars") if isinstance(body, dict) else body}
    return res


if __name__ == "__main__":
    out = {"valid": probe(key("exa")), "bogus": probe("00000000-0000-0000-0000-000000000000")}
    log(dump(out, 4000))
    out_path("f_exa_key_check.json").write_text(dump(out, 100000))
