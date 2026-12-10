# N2 verification results (2026-12-10, run 2)

Scripts: `tools/verify/` (`./run.sh <script>.py`; kotlin-genai harness: `tools/verify/genai-jvm/run.sh`).
Raw outputs go to `tools/verify/out/` (git-ignored). Keys are read from `~/purple-night/keys` and
only ever sent as headers (`x-goog-api-key`, `x-api-key`); all printed text is redacted.

Model: `gemini-4-live` on `v1beta` (Gemini Developer API). Auth via the `x-goog-api-key` header works
for the Live WebSocket (keeps the key out of URLs/logs), although the docs only show `?key=`.

## (a) Google Search grounding + function tools in one Live session: NOT VERIFIED (quota)

- Setup with `tools: [{functionDeclarations}]` → `setupComplete`.
- Any setup containing `{"googleSearch": {}}` (alone, combined as two Tool entries, or in one Tool)
  is closed immediately with `1011 You exceeded your current quota`. REST `generateContent` with
  `googleSearch` on `gemini-flash-latest` returns `429` with the same message, while plain
  `generateContent` and plain Live sessions work. So the key's project has no (or exhausted)
  Search-grounding quota; this is an account issue, not a protocol answer.
- Docs (Live API "Tools" page, gemini-4-live) show `"tools": [{"googleSearch": {}}, {"functionDeclarations": [...]}]`
  under "Combining multiple tools" with no restriction.
- **Implementation decision:** keep a capability flag `groundingWithFunctions` (default `true` for
  gemini-4-live per docs). If a session with grounding + functions fails at setup, fall back to
  PLAN.md's rule (grounding disables other tools for that session) and remember it per model.
  Re-run `tools/verify/a_grounding_tools.py` once the quota is fixed (daily quotas reset at
  midnight Pacific = 09:00 Warsaw).

## (b) Changing `thinking_level` mid-session: NOT POSSIBLE in-session; resumption only within the same mode

- `contextUpdate` accepts `systemInstruction` and `tools` (verified: a new system instruction took
  effect on the next turn).
- `contextUpdate` with `generationConfig.thinkingConfig` or `thinkingConfig` → connection closed
  `1007 Invalid JSON payload … Unknown name "generationConfig"/"thinkingConfig" at 'context_update'`.
- Resume with a handle and a different level:
  - MINIMAL (omitted) → `LOW`: **rejected**, `1007 Cannot resume session with a different model or
    thinking_level mode; use the same config or start a new session.`
  - MINIMAL → explicit `MINIMAL`: works (context kept).
  - `LOW` → `HIGH`: **works** (context kept). `LOW` → `LOW`: works.
- A fresh `LOW` session can be seeded with prior turns: `clientContent{turns:[user, model…], turnComplete:false}`
  followed by the new question (via `clientContent` or `realtimeInput.text`) → model recalled the
  seeded fact. With `historyConfig.initialHistoryInClientContent: true` a follow-up `clientContent`
  question timed out (no reply); use `realtimeInput.text` (worked) or omit `historyConfig`.
- LOW sessions report `thoughtsTokenCount` in `usageMetadata` and `interactionStatus: IDLE` with
  `turnComplete`.
- **Implementation decision:** "Think harder" from MINIMAL = close the session and open a new one at
  LOW/MEDIUM seeded with the conversation so far (transcript turns from our own history), tools
  switched to NON_BLOCKING. Between LOW/MEDIUM/HIGH, reconnect with the resumption handle.
  (PLAN.md assumed resumption-handle reconnect works for every change; noted in PROGRESS questions.)

## (c) Voices API: NO sample/preview audio

- `GET /v1beta/voices?type=prebuilt` → 200, response in **snake_case**: `{voices: [...], next_page_token}`,
  page size max 1000, **2,150 voices** over 3 pages (the same list without `type`).
- Fields per voice (all present on every entry): `id`, `type`, `display_name`, `language_code`,
  `region_code`, `accent`, `persona`, `context`, `gender`, `pitch`, `description`. No audio, URL or
  sample field.
- Previews can be generated on demand: a Live session with `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName = <id>`
  (lower-case id and display name both accepted) reading a fixed sentence gave ~2.5 s of
  `audio/pcm;rate=24000` in ~3 s total (setup ~250–300 ms). Cost ≈ fractions of a cent.
- **Implementation decision:** voice picker filters on the metadata fields; "preview" runs a short
  Live session with that voice and caches the PCM per voice id on device.

## (d) kotlin-genai (`com.google.genai:google-genai-kotlin:2.5.0`) Live on the JVM: WORKS

Harness: `tools/verify/genai-jvm` (JDK 21, aarch64 Linux). All against `gemini-4-live`:

| Check | Result |
|---|---|
| connect + `setupComplete` | yes (~1.1 s incl. TLS) |
| `sendRealtimeInput(text)` → tool call (`behavior = NON_BLOCKING`) → `sendToolResponse(scheduling = WHEN_IDLE)` | tool called; result spoken in the following turn |
| `sendContextUpdate(systemInstruction)` | applied on next turn |
| audio in: 16 kHz PCM in 40 ms chunks + trailing silence | VAD ended the turn, `inputTranscription` correct, audio reply |
| session resumption handle (`sessionResumptionUpdate`) → reconnect | context kept |
| `thinkingConfig(LOW)` | `thoughtsTokenCount` in usage, `interactionStatus = IDLE` |
| `usageMetadata`, `goAway`, `toolCallCancellation`, `voiceActivity` | typed fields present |

Gaps vs the raw protocol:
- Default API version is `v1` → the Live socket 404s. Must pass `HttpOptions(apiVersion = "v1beta")`.
- `LiveConnectConfig` has no `historyConfig` (the setup type has it, the connect config doesn't).
- `FunctionResponse.scheduling` is a sibling field (the docs' raw example puts `scheduling` inside
  `response`); the SDK form worked.
- `LiveSession` is a final class (no interface) and `receive()` is a cold Flow over one socket
  channel: one collector at a time. `close()` cancels without a close handshake (`closeSession()` is graceful).
- Unknown server fields are dropped by the typed model, so new protocol fields need an SDK update.
- Dependencies: Ktor client (OkHttp engine), google-auth-library + Guava + google-http-client,
  grpc-context, opencensus. **No `com.google.android.gms` / `com.google.firebase`.**
- **Decision:** implement `LiveSession` (our interface) on kotlin-genai, as PLAN.md says, with a thin
  adapter; keep the raw-protocol JSON knowledge (from these scripts) for the fake server in tests.

## (e) Exa

| Call | Latency (wall, from Warsaw) | `searchTime` | Cost (`costDollars.total`) |
|---|---|---|---|
| `/search` `type: lite`, 5 results + highlights | median 289 ms (264–391) | 100–226 ms | 0.004 |
| `/search` `type: auto`, 5 results + highlights | 1.25–2.0 s | 1.1–1.9 s | 0.007 |
| `/contents` 1 URL, `text.maxCharacters: 4000` | 188 ms (cached) | — | 0.001 |
| Agent `POST /agent/runs` `effort: minimal`, SSE | created 0.55 s, sources 4.7 s, completed 7.9 s | — | 0.012 |

- `/search` response keys: `requestId`, `resolvedSearchType`, `results`, `searchTime`, `costDollars`
  (`{total, search: {neural}}`). Results: `id`, `url`, `title`, `highlights`, optional
  `publishedDate`, `author`, `image`.
- `/contents`: `statuses[{id, status, source}]`, `costDollars {total, contents: {text}}`.
- Agent SSE event types seen: `agent_run.created`, `agent_run.started`, `agent_run.output_item.added`,
  `agent_run.function_call_arguments.done`, `agent_run.source.added`, `agent_run.search_trace`,
  `agent_run.completed`. Completed run: `status`, `stopReason`, `output {text, grounding[]}`,
  `usage {searches, agentComputeUnits, emails, phoneNumbers}`,
  `costDollars {total, search, agentCompute, emails, phoneNumbers}`. `output.text` contains Markdown
  (bold, links): strip before handing it to the voice model / captions.
- Auth header `x-api-key` works for all endpoints.
- Key check (D1c, `tools/verify/f_exa_key_check.py`, 2026-12-10): `POST /search` with body `{}` is
  authenticated before validation: valid key → 400 `INVALID_REQUEST_BODY`, bogus key → 401
  `INVALID_API_KEY`; nothing is billed. `GET /api-keys` is 404. The cheapest billed alternative is
  `/contents` with one URL ($0.001). Settings uses the free probe; out-of-credits (402) may only
  show on the first real search.

## Extra: Live `usageMetadata` (gemini-4-live)

`tools/verify/usage_probe.py`: one `usageMetadata` per model turn (on the turnComplete message),
**per turn, not cumulative**, but `promptTokenCount` covers the whole context re-read on that turn
(turn 2's prompt includes turn 1's audio output as `AUDIO` tokens). Example:
`{"promptTokenCount":128,"responseTokenCount":34,"promptTokensDetails":[{"modality":"TEXT","tokenCount":53},{"modality":"AUDIO","tokenCount":41}],"responseTokensDetails":[{"modality":"AUDIO","tokenCount":34}],"thoughtsTokenCount":32}`.
Thought tokens appear even at MINIMAL. `promptTokensDetails` can sum to less than
`promptTokenCount` (system instruction etc.); the cost tracker bills the remainder as TEXT.
Output audio ≈ 32 tokens/s (41 tokens for ~1.3 s of speech).

## Extra: Live failure modes (`tools/verify/errors_probe.py`)

All failures arrive as a WebSocket close right after `setup` (the HTTP upgrade itself succeeds):

| Cause | Close code | Reason text (prefix) | Purple error |
|---|---|---|---|
| invalid API key | 1007 | `API key not valid. Please pass a valid API key.` | invalid key |
| unknown / non-Live model | 1008 | `models/… is not found for API version v1beta, or is not supported for bidiGenerateContent` | model unavailable |
| quota (e.g. grounding) | 1011 | `You exceeded your current quota…` | rate limit / quota |
| unknown setup field | 1007 | `Invalid JSON payload received. Unknown name …` | bug (unknown) |
| resume across thinking modes | 1007 | `Cannot resume session with a different model or thinking_level mode…` | handled (reseed) |
