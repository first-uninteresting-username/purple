"""D2(a) step 2: full thread round trip against the local T3 Code server, in a throwaway project.

scratch project (t3 project add) → pair → /ws: subscribeShell, launchThread (initial message) →
watch thread.updated until the run ends → GET transcript → message.dispatch (queue_after_active) →
watch → thread.delete → project remove --force → revoke. Records frames to out/ (local only)."""
import asyncio
import json
import os
import shutil
import subprocess
import tempfile
import time
import uuid

import websockets

from t3_common import BASE_DIR, exchange, http, log, mint_pairing_token, origin, out_path, redact, revoke_own_sessions

TERMINAL = {"completed", "interrupted", "failed", "cancelled", "rolled_back", "idle"}
MODEL = {"instanceId": "claudeAgent", "model": "claude-haiku-5-5"}


class Rpc:
    def __init__(self, ws):
        self.ws, self.next_id, self.log = ws, 1, []
        self.replies: dict[str, asyncio.Queue] = {}

    async def send(self, msg):
        self.log.append({"out": msg})
        await self.ws.send(json.dumps(msg))

    async def request(self, tag, payload):
        rid = str(self.next_id)
        self.next_id += 1
        self.replies[rid] = asyncio.Queue()
        await self.send({"_tag": "Request", "id": rid, "tag": tag, "payload": payload, "headers": []})
        return rid

    async def pump(self):
        async for raw in self.ws:
            m = json.loads(raw)
            self.log.append({"in": m})
            if m.get("_tag") == "Ping":
                await self.send({"_tag": "Pong"})
                continue
            rid = m.get("requestId")
            if m.get("_tag") == "Chunk":
                await self.send({"_tag": "Ack", "requestId": rid})
            if rid in self.replies:
                await self.replies[rid].put(m)

    async def call(self, tag, payload, timeout=30):
        rid = await self.request(tag, payload)
        while True:
            m = await asyncio.wait_for(self.replies[rid].get(), timeout)
            if m["_tag"] == "Exit":
                return m["exit"]


async def wait_thread(rpc, shell_rid, thread_id, timeout=180, seen=None):
    """Consumes shell chunks until the thread's status is terminal after having been active."""
    deadline = time.monotonic() + timeout
    statuses = seen if seen is not None else []
    while time.monotonic() < deadline:
        m = await asyncio.wait_for(rpc.replies[shell_rid].get(), deadline - time.monotonic())
        for v in m.get("values", []):
            if v.get("kind") == "thread.updated" and v["thread"]["id"] == thread_id:
                t = v["thread"]
                statuses.append((t["status"], t.get("activityRunStatus"), bool(t.get("pendingRuntimeRequest"))))
                if t["status"] in TERMINAL and any(s[0] not in TERMINAL for s in statuses):
                    return t
    raise TimeoutError(statuses)


async def main_async(project_id, bearer):
    url = origin().replace("http", "ws", 1) + "/ws?orchestrationProtocol=2"
    async with websockets.connect(url, additional_headers={"authorization": f"Bearer {bearer}"}, max_size=None) as ws:
        rpc = Rpc(ws)
        pump = asyncio.create_task(rpc.pump())
        try:
            shell = await rpc.request("orchestration.subscribeShell", {})
            await asyncio.sleep(1)
            thread_id = str(uuid.uuid4())
            t0 = time.monotonic()
            launch = await rpc.call("orchestration.launchThread", {
                "commandId": str(uuid.uuid4()), "threadId": thread_id, "creationSource": "mobile",
                "projectId": project_id, "title": "Purple verify (delete me)", "modelSelection": MODEL,
                "runtimeMode": "approval-required", "interactionMode": "default",
                "workspaceStrategy": {"type": "root"},
                "initialMessage": {"text": "Reply with exactly the word: pong. Do not use any tools.", "attachments": []},
            })
            log("launch exit:", launch["_tag"], json.dumps(launch)[:300] if launch["_tag"] != "Success" else list(launch["value"].keys()))
            seen = []
            t = await wait_thread(rpc, shell, thread_id, seen=seen)
            log(f"run 1 ended in {time.monotonic() - t0:.1f}s:", t["status"], "statuses:", seen)
            log("latestVisibleMessage:", t["latestVisibleMessage"])
            status, tr = http("GET", f"/api/orchestration/threads/{thread_id}/transcript", bearer=bearer)
            if status != 200:
                status, tr = http_proto("GET", f"/api/orchestration/threads/{thread_id}/transcript", bearer)
            log("transcript:", status, [(i.get("type") or i.get("kind"), (i.get("role"), (i.get("text") or "")[:40])) for i in (tr.get("items", []) if isinstance(tr, dict) else [])])
            out_path("t3_b_transcript.json").write_text(redact(json.dumps(tr, indent=1)))

            send = await rpc.call("orchestration.dispatchCommand", {
                "type": "message.dispatch", "createdBy": "user", "creationSource": "mobile",
                "commandId": str(uuid.uuid4()), "threadId": thread_id, "messageId": str(uuid.uuid4()),
                "text": "Now reply with exactly: pong 2", "attachments": [],
                "dispatchMode": {"type": "queue_after_active"},
            })
            log("dispatch exit:", json.dumps(send)[:300])
            seen = []
            t = await wait_thread(rpc, shell, thread_id, seen=seen)
            log("run 2 ended:", t["status"], seen, "latest:", t["latestVisibleMessage"])

            bad = await rpc.call("orchestration.dispatchCommand", {"type": "message.dispatch", "threadId": "nope"})
            log("invalid command exit:", json.dumps(bad)[:400])

            delete = await rpc.call("orchestration.dispatchCommand", {
                "type": "thread.delete", "commandId": str(uuid.uuid4()), "threadId": thread_id})
            log("delete exit:", json.dumps(delete)[:200])
        finally:
            out_path("t3_b_ws_log.json").write_text(redact(json.dumps(rpc.log, indent=1)))
            pump.cancel()


def http_proto(method, path, bearer):
    import urllib.request
    req = urllib.request.Request(origin() + path, method=method, headers={
        "authorization": f"Bearer {bearer}", "x-t3-orchestration-protocol": "2", "accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:300]


def main():
    scratch = tempfile.mkdtemp(prefix="purple-t3-verify-", dir=os.path.expanduser("~/Agents"))
    subprocess.run(["git", "init", "-q", scratch], check=True)
    subprocess.run(["t3", "project", "add", "--base-dir", BASE_DIR, "--title", "purple-verify-scratch", scratch],
                   check=True, capture_output=True, text=True)
    try:
        url, token = mint_pairing_token()
        bearer = exchange(token)["access_token"]
        status, shell = http_proto("GET", "/api/orchestration/shell", bearer)
        log("REST shell with protocol header:", status, list(shell.keys()) if isinstance(shell, dict) else shell)
        snap = shell.get("snapshot", shell) if isinstance(shell, dict) else {}
        project = next(p for p in snap["projects"] if p["workspaceRoot"] == scratch)
        asyncio.run(main_async(project["id"], bearer))
    finally:
        r = subprocess.run(["t3", "project", "remove", "--base-dir", BASE_DIR, "--force", scratch], capture_output=True, text=True)
        log("project remove:", r.returncode, r.stderr.strip()[:200])
        shutil.rmtree(scratch, ignore_errors=True)
        log("revoked sessions:", revoke_own_sessions())


if __name__ == "__main__":
    main()
