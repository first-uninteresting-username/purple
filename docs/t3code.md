# T3 Code protocol notes (D2a)

How Purple talks to the user's own T3 Code server, as found in the installed package (`t3` 0.1.10,
sources from its bundled source maps, upstream `pingdotgg/t3code`) and verified against the local
server on 2026-12-10 with `tools/verify/t3_a_pair.py` and `tools/verify/t3_b_thread.py` (scratch
project and thread, both deleted afterwards; every session revoked; no token printed or stored).

## Transport and server

- One HTTP origin serves everything: the web app, REST (`/api/...`), OAuth (`/oauth/...`), the RPC
  socket (`/ws`) and an agent-only MCP endpoint (`/mcp`). On nisha: `t3 serve --host 127.0.0.1
  --port 3773`, reached from the phone through the Cloudflare tunnel (HTTPS → `wss://` for `/ws`).
- `GET /.well-known/t3/environment` (no auth): `environmentId`, `label` (host name),
  `serverVersion`, `orchestrationProtocolVersion` (2), `capabilities{…}`. Purple uses it to check
  the URL and show "Connected to nisha".

## Pairing and auth (what the official clients do)

1. `t3 pair` (or the web UI) mints a **one-time pairing token**, default TTL 5 min, printed with a
   QR code and a link `https://<origin>/pair#token=<token>`. Scopes can be narrowed with
   `--scope`; Purple only needs `orchestration:read` + `orchestration:operate`.
2. The client exchanges it (RFC 8693 token exchange, form-encoded):
   ```
   POST /oauth/token
   grant_type=urn:ietf:params:oauth:grant-type:token-exchange
   subject_token=<pairing token>
   subject_token_type=urn:t3:params:oauth:token-type:environment-bootstrap
   requested_token_type=urn:ietf:params:oauth:token-type:access_token
   [scope=…] client_label=Purple client_device_type=mobile client_os=Android
   ```
   → `{access_token, token_type: "Bearer", expires_in: 2591999 (30 days), scope}`. The pairing
   token is spent: a second exchange gets 401 `invalid_credential`. (With a `DPoP` proof header the
   server issues 1-hour DPoP tokens instead; Purple uses plain bearer, like `t3 auth session issue`.)
3. Every request then carries `Authorization: Bearer <access_token>`. A bad/revoked/expired token
   → 401 `{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"invalid_credential"}`.
   There is no refresh token: after 30 days (or a revoke in T3 → Settings → Connections, or
   `t3 auth session revoke`) Purple asks the user to pair again.
- The `/ws` upgrade accepts the same `Authorization` header (browsers use a short-lived
  `?wsTicket=` from `POST /api/auth/websocket-ticket/rpc` because they can't set headers; OkHttp
  can, so Purple doesn't need tickets).
- `/mcp` only accepts MCP-client sessions (MCP OAuth with an approval code), not paired clients,
  so Purple does not use it (PLAN.md: pair like the official clients).

## REST (orchestration reads)

All need `x-t3-orchestration-protocol: 2` (without it: 400).
- `GET /api/orchestration/shell` → shell snapshot (see below) + `projectIdentities`.
- `GET /api/orchestration/threads/{threadId}/transcript` → `{threadId, title, updatedAt,
  items[]}`; each `items[i].item` has `type` (`user_message`, `assistant_message`,
  `command_execution`, `checkpoint`, tool/plan items…), `status`, `text` for messages,
  `runId`, `ordinal`. **Latest reply = last `assistant_message` item's `text`.**

## RPC socket `/ws?orchestrationProtocol=2`

Effect RPC (`effect@4.1.3` `effect/rpc`), JSON serialization, one JSON object per WebSocket text
frame. Without `orchestrationProtocol=2` the upgrade is refused with 426.

Client → server:
- `{"_tag":"Request","id":"1","tag":"<method>","payload":{…},"headers":[]}` (ids are strings).
- `{"_tag":"Ack","requestId":"1"}` after **every** `Chunk` of a stream (flow control: the server
  stops sending without acks).
- `{"_tag":"Interrupt","requestId":"1","interruptors":[]}` cancels a stream.
- `{"_tag":"Pong"}` in answer to `{"_tag":"Ping"}`.

Server → client:
- `{"_tag":"Chunk","requestId":"1","values":[…]}` stream items.
- `{"_tag":"Exit","requestId":"1","exit":{"_tag":"Success","value":…}}` or
  `{"_tag":"Failure","cause":[{"_tag":"Fail","error":…}|{"_tag":"Die","defect":"…"}]}` (schema
  errors come back as `Die` with a message like `Missing key at ["createdBy"]`).
- `{"_tag":"Defect","defect":…}` ends every pending request (socket-level).

Methods Purple uses:

| Method | Payload | Result |
|---|---|---|
| `orchestration.subscribeShell` | `{}` (optional `afterSequence`) | stream: `{kind:"snapshot",snapshot}`, `{kind:"synchronized"}`, then `{kind:"thread.updated",sequence,location,thread}`, `thread.removed`, `project.updated`, `project.removed` |
| `orchestration.launchThread` | `{commandId, threadId?, creationSource:"mobile", projectId, title, modelSelection, runtimeMode, interactionMode:"default", workspaceStrategy:{type:"root"}, initialMessage:{text, attachments:[]}}` | `{threadId, projection, resumed, sequence}` |
| `orchestration.dispatchCommand` | `{type:"message.dispatch", createdBy:"user", creationSource:"mobile", commandId, threadId, messageId, text, attachments:[], dispatchMode:{type:"queue_after_active"}}` | `{sequence}` |
| `orchestration.dispatchCommand` | `{type:"thread.delete", commandId, threadId}` (verify cleanup only) | `{sequence}` |

Thread controls (D2f, verified 2026-12-11 with `tools/verify/t3_c_controls.py`; all need only
`orchestration:operate` / `:read`):

| Method / command | Payload | Notes |
|---|---|---|
| `server.getConfig` | `{}` | `providers[]`: `instanceId`, `displayName`, `enabled`, `installed`, `models[]` (`slug`, `name`, `aliases`, `isDefault`, `isLegacy`, `capabilities.optionDescriptors[]`: the effort control is a `select` with id `effort`, choices `low…max`) |
| `runtime-request.respond` | `{requestId, decision}` (`accept`, `acceptForSession`, `acceptAlways`, `decline`, `cancel`) + optional `feedback`, or `{requestId, answers: {questionId: string \| string[]}}` | `requestId` = shell `pendingRuntimeRequest.id`; the details are the transcript's `approval_request` (`requestKind`, `prompt` = the command) / `user_input_request` (`questions[]`) item |
| `thread.stop` | `{threadId, reason?}` | run ends `interrupted` |
| `thread.archive` / `thread.delete` | `{threadId}` | archive sends `thread.removed` on the shell stream |
| `thread.model-selection.set` | `{threadId, modelSelection: {instanceId, model, options: [{id, value}]}}` | options may also arrive as a legacy object |
| `thread.runtime-mode.set` / `thread.interaction-mode.set` | `{threadId, runtimeMode}` / `{threadId, interactionMode: default\|plan}` | |
| `launchThread` `workspaceStrategy` | `{type:"root"}` or `{type:"worktree", baseRef, branch?, startFromOrigin?}` | |

`commandId`, `threadId`, `messageId`: client-made UUIDs (the server derives its own message ids).
`queue_after_active` = the same as `t3 thread send`: a busy thread gets it as its next turn,
nothing is interrupted.

## Data model (shell snapshot)

`snapshot = {schemaVersion, snapshotSequence, projects[], threads[], archivedThreads[]}`.
- Project: `id`, `title`, `workspaceRoot`, `defaultModelSelection` (nullable), `archivedAt`, …
- Thread (`OrchestrationV2ThreadShell`): `id`, `projectId`, `title`, `status`, `modelSelection
  {instanceId, model, options[]}`, `runtimeMode` (`approval-required|auto-accept-edits|auto|
  full-access`), `interactionMode`, `activeRunId`, `activityRunStatus`, `latestRunCompletedAt`,
  `pendingRuntimeRequest` (`{id, kind, createdAt, blocking?, userOnly?}` or null), `lastError`,
  `latestVisibleMessage` (`{id, role, text, updatedAt}` or null; null on every update we saw, so
  Purple reads replies from the transcript), `updatedAt`, `archivedAt`, `deletedAt`, …
- Thread `status`: `idle` or a run status: `preparing`, `queued`, `starting`, `running`,
  `waiting`, `completed`, `interrupted`, `failed`, `cancelled`, `rolled_back`.
  Observed run: `preparing → starting → running → waiting → completed` (~5 s for a one-word
  reply). `waiting` also shows briefly at the end of a normal turn, so **"needs an answer" =
  `pendingRuntimeRequest != null` (and `blocking != false`)**, not `waiting`.
- "Finished" = status moves from an active one (`preparing|queued|starting|running|waiting`) to a
  terminal one (`completed|interrupted|failed|cancelled|rolled_back`) or `idle`.

## Purple's choices

- New threads copy `modelSelection` and `runtimeMode` from the project's `defaultModelSelection`
  / newest thread in that project (else the newest thread anywhere): they run the way the user's
  own threads run. Title = first 60 characters of the spoken message.
- Reads use REST (stateless, cheap); a `/ws` shell subscription runs only while a Purple session
  is open and the user has asked about a thread (D2e), reconnecting with backoff.
- Fixtures for the fake server (`core/t3/src/test/resources/t3/`) are the recorded scratch-thread
  frames with the user's other projects/threads replaced by synthetic ones (the repo is public).
