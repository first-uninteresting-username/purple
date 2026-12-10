"""Turns the local recordings of t3_b_thread.py into public test fixtures for :core:t3.

The repo is public: the recorded shell snapshot lists the user's real projects and threads, so it
is replaced by synthetic ones cloned from the scratch thread's shape. Paths and the user name are
rewritten. Run after t3_b_thread.py: python3 tools/verify/t3_make_fixtures.py"""
import copy
import json
import os
import pathlib
import re

HERE = pathlib.Path(__file__).parent
OUT = HERE.parent.parent / "core/t3/src/test/resources/t3"
log = json.loads((HERE / "out/t3_b_ws_log.json").read_text())
transcript = json.loads((HERE / "out/t3_b_transcript.json").read_text())

launch = next(e["out"] for e in log if "out" in e and e["out"].get("tag") == "orchestration.launchThread")
scratch_thread = launch["payload"]["threadId"]
scratch_project = launch["payload"]["projectId"]
home = os.path.expanduser("~")


def scrub(text: str) -> str:
    text = re.sub(re.escape(home) + r"/Agents/purple-t3-verify-[A-Za-z0-9_]+", "/home/user/scratch", text)
    return text.replace(home, "/home/user")


updates = [v["thread"] for e in log if "in" in e for v in e["in"].get("values", []) if v.get("kind") == "thread.updated" and v["thread"]["id"] == scratch_thread]
template = updates[-1]


def synthetic(i, project_id, title, status, pending=None):
    t = copy.deepcopy(template)
    tid = f"00000000-0000-4000-8000-00000000000{i}"
    t.update(id=tid, projectId=project_id, title=title, status=status, pendingRuntimeRequest=pending,
             activeRunId=None if status in ("completed", "idle", "failed") else f"run:thread:{tid}:ordinal:1",
             activityRunStatus=None if status in ("completed", "idle", "failed") else status,
             latestRunId=f"run:thread:{tid}:ordinal:1", lineage={"parentThreadId": None, "relationshipToParent": None, "rootThreadId": tid},
             activeProviderThreadId=None, worktreePath=None)
    return t


snapshot_msg = next(e["in"] for e in log if "in" in e and e["in"].get("values", [{}])[0].get("kind") == "snapshot")
snap = snapshot_msg["values"][0]["snapshot"]
project = next(p for p in snap["projects"] if p["id"] == scratch_project) if any(p["id"] == scratch_project for p in snap["projects"]) else None
proj_template = project or snap["projects"][0]
p1 = dict(copy.deepcopy(proj_template), id=scratch_project, title="purple-verify-scratch", workspaceRoot="/home/user/scratch", repositoryIdentity=None)
p2 = dict(copy.deepcopy(proj_template), id="11111111-1111-4111-8111-111111111111", title="website", workspaceRoot="/home/user/website", repositoryIdentity=None, defaultModelSelection=None)
snap.update(projects=[p1, p2], archivedThreads=[], threads=[
    synthetic(1, p2["id"], "Fix the contact form", "completed"),
    synthetic(2, p2["id"], "Migrate to the new router", "running"),
    synthetic(3, p1["id"], "Write release notes", "waiting",
              pending={"id": "runtime-request:1", "kind": "user-input", "createdAt": "2026-12-10T10:41:00.000Z", "blocking": True}),
])
snap.pop("projectIdentities", None)
snapshot_msg["values"][0].pop("resolvedRepositoryIdentityRoots", None)

def keep(v):
    k = v.get("kind")
    if k == "snapshot":
        return v["snapshot"] is snap
    if k and k.startswith("thread."):
        return v.get("thread", {}).get("id", v.get("threadId")) == scratch_thread
    if k and k.startswith("project."):
        return False
    return True


lines = []
dropped_chunks = 0
skip_next_ack = False
for e in log:
    d, m = ("out", e["out"]) if "out" in e else ("in", e["in"])
    if d == "in" and m.get("_tag") == "Chunk":
        m = dict(m, values=[v for v in m["values"] if keep(v)])
        if not m["values"]:
            dropped_chunks += 1
            skip_next_ack = True
            continue
    if d == "out" and m.get("_tag") == "Ack" and skip_next_ack:
        skip_next_ack = False
        continue
    skip_next_ack = False
    lines.append(json.dumps({"dir": d, "msg": m}, separators=(",", ":")))
OUT.mkdir(parents=True, exist_ok=True)
(OUT / "thread_round_trip.jsonl").write_text(scrub("\n".join(lines)) + "\n")
(OUT / "transcript.json").write_text(scrub(json.dumps(transcript, indent=1)))
(OUT / "shell_snapshot.json").write_text(scrub(json.dumps({"snapshot": snap}, indent=1)))
print("fixtures:", [p.name for p in OUT.iterdir()], "scratch thread", scratch_thread)
