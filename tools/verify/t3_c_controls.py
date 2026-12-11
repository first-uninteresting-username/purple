"""T3 thread controls (approvals, settings, stop, archive, delete, models) against the local server.

scratch project → pair → server.getConfig (models/effort shapes) → launchThread approval-required
asking for a shell command → approval_request in the transcript → runtime-request.respond decline →
runtime-mode/model-selection/interaction-mode set → busy run + thread.stop → thread.archive →
thread.delete → project remove → revoke. Haiku, tiny prompts. Nothing secret is printed."""
import asyncio
import json
import os
import shutil
import subprocess
import tempfile
import time
import uuid

import websockets

from t3_common import BASE_DIR, exchange, log, mint_pairing_token, origin, out_path, redact, revoke_own_sessions
from t3_b_thread import Rpc, http_proto, TERMINAL

MODEL = {"instanceId": "claudeAgent", "model": "claude-haiku-5-5"}


def cid():
    return str(uuid.uuid4())


async def wait_for(rpc, shell_rid, thread_id, pred, timeout=180, removed_ok=False):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        m = await asyncio.wait_for(rpc.replies[shell_rid].get(), deadline - time.monotonic())
        for v in m.get("values", []):
            if v.get("kind") == "thread.updated" and v["thread"]["id"] == thread_id and pred(v["thread"]):
                return v["thread"]
            if removed_ok and v.get("kind") == "thread.removed" and v.get("threadId") == thread_id:
                return {"removed": True}
    raise TimeoutError()


def exit_summary(e):
    return "Success" if e["_tag"] == "Success" else json.dumps(e)[:400]


async def main_async(project_id, bearer):
    url = origin().replace("http", "ws", 1) + "/ws?orchestrationProtocol=2"
    async with websockets.connect(url, additional_headers={"authorization": f"Bearer {bearer}"}, max_size=None) as ws:
        rpc = Rpc(ws)
        pump = asyncio.create_task(rpc.pump())
        try:
            cfg = await rpc.call("server.getConfig", {})
            log("getConfig:", cfg["_tag"])
            effort_id, effort_choice = None, None
            if cfg["_tag"] == "Success":
                for p in cfg["value"].get("providers", []):
                    models = p.get("models", [])
                    log(" provider", p.get("instanceId"), p.get("driver"), "enabled", p.get("enabled"), "installed", p.get("installed"),
                        "models", [m.get("slug") for m in models][:6])
                    for m in models:
                        descs = ((m.get("capabilities") or {}).get("optionDescriptors") or [])
                        if p.get("instanceId") == MODEL["instanceId"] and m.get("slug") == MODEL["model"]:
                            log("  haiku descriptors:", [(d.get("id"), d.get("type"), d.get("role"), [o.get("id") for o in d.get("options", [])]) for d in descs])
                            for d in descs:
                                if d.get("type") == "select" and d.get("options"):
                                    effort_id, effort_choice = d["id"], d["options"][0]["id"]
            shell = await rpc.request("orchestration.subscribeShell", {})
            await asyncio.sleep(1)
            tid = cid()
            launch = await rpc.call("orchestration.launchThread", {
                "commandId": cid(), "threadId": tid, "creationSource": "mobile", "projectId": project_id,
                "title": "Purple verify controls (delete me)", "modelSelection": MODEL,
                "runtimeMode": "approval-required", "interactionMode": "default", "workspaceStrategy": {"type": "root"},
                "initialMessage": {"text": "Run the shell command `touch purple-approval-test.txt` in the current directory, then say done.", "attachments": []},
            })
            log("launch:", exit_summary(launch))
            t = await wait_for(rpc, shell, tid, lambda t: t.get("pendingRuntimeRequest") or (t["status"] in TERMINAL and t["status"] != "idle"))
            pending = t.get("pendingRuntimeRequest")
            log("pending:", pending, "activeRunId set:", bool(t.get("activeRunId")))
            status, tr = http_proto("GET", f"/api/orchestration/threads/{tid}/transcript", bearer)
            items = [i.get("item", {}) for i in tr.get("items", [])] if isinstance(tr, dict) else []
            req = [i for i in items if i.get("type") in ("approval_request", "user_input_request")]
            log("request items:", [{k: v for k, v in i.items() if k in ("type", "requestId", "requestKind", "prompt", "reason", "options", "status")} for i in req])
            if pending:
                r = await rpc.call("orchestration.dispatchCommand", {
                    "type": "runtime-request.respond", "commandId": cid(), "threadId": tid, "requestId": pending["id"],
                    "decision": "decline", "feedback": "Don't create files; just say ok."})
                log("respond decline:", exit_summary(r))
                t = await wait_for(rpc, shell, tid, lambda t: t["status"] in TERMINAL and not t.get("pendingRuntimeRequest"))
                log("after decline:", t["status"])
            for cmd in (
                {"type": "thread.runtime-mode.set", "runtimeMode": "full-access"},
                {"type": "thread.interaction-mode.set", "interactionMode": "plan"},
                {"type": "thread.interaction-mode.set", "interactionMode": "default"},
                {"type": "thread.model-selection.set", "modelSelection": dict(MODEL, **({"options": [{"id": effort_id, "value": effort_choice}]} if effort_id else {}))},
            ):
                r = await rpc.call("orchestration.dispatchCommand", dict(cmd, commandId=cid(), threadId=tid))
                log(cmd["type"], json.dumps({k: v for k, v in cmd.items() if k != "type"})[:120], "→", exit_summary(r))
            send = await rpc.call("orchestration.dispatchCommand", {
                "type": "message.dispatch", "createdBy": "user", "creationSource": "mobile", "commandId": cid(),
                "threadId": tid, "messageId": cid(), "text": "Write the numbers from 1 to 400, one per line.",
                "attachments": [], "dispatchMode": {"type": "queue_after_active"}})
            log("dispatch long run:", exit_summary(send))
            t = await wait_for(rpc, shell, tid, lambda t: t["status"] == "running")
            stop = await rpc.call("orchestration.dispatchCommand", {"type": "thread.stop", "commandId": cid(), "threadId": tid, "reason": "Stopped from Purple"})
            log("stop:", exit_summary(stop))
            t = await wait_for(rpc, shell, tid, lambda t: t["status"] in TERMINAL, timeout=60)
            log("after stop:", t["status"])
            arch = await rpc.call("orchestration.dispatchCommand", {"type": "thread.archive", "commandId": cid(), "threadId": tid})
            log("archive:", exit_summary(arch))
            # Archived threads leave the live shell: thread.removed (or an update with archivedAt).
            t = await wait_for(rpc, shell, tid, lambda t: t.get("archivedAt"), timeout=20, removed_ok=True)
            log("archived:", t.get("removed") or bool(t.get("archivedAt")))
            delete = await rpc.call("orchestration.dispatchCommand", {"type": "thread.delete", "commandId": cid(), "threadId": tid})
            log("delete:", exit_summary(delete))
        finally:
            out_path("t3_c_ws_log.json").write_text(redact(json.dumps(rpc.log, indent=1)))
            pump.cancel()


def main():
    scratch = tempfile.mkdtemp(prefix="purple-t3-verify-", dir=os.path.expanduser("~/Agents"))
    subprocess.run(["git", "init", "-q", scratch], check=True)
    subprocess.run(["t3", "project", "add", "--base-dir", BASE_DIR, "--title", "purple-verify-scratch", scratch],
                   check=True, capture_output=True, text=True)
    try:
        url, token = mint_pairing_token()
        bearer = exchange(token)["access_token"]
        status, shell = http_proto("GET", "/api/orchestration/shell", bearer)
        snap = shell.get("snapshot", shell)
        project = next(p for p in snap["projects"] if p["workspaceRoot"] == scratch)
        asyncio.run(main_async(project["id"], bearer))
    finally:
        r = subprocess.run(["t3", "project", "remove", "--base-dir", BASE_DIR, "--force", scratch], capture_output=True, text=True)
        log("project remove:", r.returncode, r.stderr.strip()[:200])
        shutil.rmtree(scratch, ignore_errors=True)
        log("revoked sessions:", revoke_own_sessions())


if __name__ == "__main__":
    main()
