STATUS: ALL_DONE

# Progress

Handoff file for sequential agent runs (see PLAN.md for the spec). Newest notes at the bottom of
each section. Branch `auto/2026-12-10` continues from `night/2026-12-10` (draft PR #1, all of N1–N14
done; see the decisions below).

## Tasks (in order)
Each task: break it into small commits, CI green, tick it. Shared rules are in the run brief.

- [x] D1 M1–3 polish: (a) earcons: synthesized short OGGs per PLAN.md, played by the existing
      earcon effects (replace the haptic-click stand-in; keep haptics where the plan wants them);
      (b) voice previews in the settings voice picker (short Live session per voice, cached per
      voice id, docs/verify.md (c)); (c) Exa key validation in settings (cheapest real call, clear
      error states); (d) presence shape fidelity: Thinking's wavy edge, Reconnecting's wavy
      outline as PLAN.md describes (re-record :feature:sheet baselines via the CI workflow);
      (e) commit the Room schema JSON exported by CI into `core/data/schemas/` and make CI fail
      when the schema changes without the JSON.
- [x] D2 T3 Code native connection (PLAN.md "T3 Code"). First research and VERIFY, then build:
      (a) find out how T3 Code clients talk to the server: this machine runs `t3 serve --host
      127.0.0.1 --port 3773 --base-dir ~/.t3 ~/Agents` (NixOS-config `modules/t3code`), reachable
      from the phone through a Cloudflare tunnel (`modules/t3code-tunnel`); `t3 pair` mints
      pairing tokens; the web/mobile client at app.t3.codes uses the same server. Read the
      installed package (`readlink -f $(which t3)`, version 0.1.10) and its upstream source.
      Document protocol, auth/pairing, thread/project/run/message model and push events in
      `docs/t3code.md`. Verify with a script in `tools/verify/` against the local server, using
      only a throwaway scratch project/thread you remove afterwards; never print, commit or log
      pairing tokens, and revoke any token you mint (`t3 auth`). (b) new pure-JVM module
      `:core:t3`: client (connect, auth, reconnect with backoff, typed requests and push events),
      tested against a fake server built from recorded traffic. (c) pairing in settings: paste or
      scan a pairing link, credential in the Keystore-backed key store, connection status.
      (d) voice tools in `:core:tools`: list projects and threads with status, read a thread's
      latest reply (short spoken summary + full text in a sheet card), send a message to a thread,
      start a thread in a project; sending/starting are side-effect tools through the
      confirmation gate and need an unlocked phone. (e) while a session is open, say when a
      thread the user asked about finishes or needs an answer.
- [x] D3 Audio routing & entry points (PLAN.md "Audio & lifecycle", "System integration",
      "Privacy, persona, entry points, layouts"): Bluetooth (SCO / LE audio) and wired headset
      routing via AudioManager communication-device APIs, fallback order, route changes
      mid-session; headset/media button to start, interrupt, end; Quick Settings tile; any other
      v1 entry points in the plan. Routing decisions test-first on the JVM.
- [x] D4 M4 history: write conversation, turn, source and tool-call rows from the session
      controller; attach usage/cost rows to their conversation; retention settings wired to the
      existing cleanup.
- [x] D5 M4 history screen in `:feature:history` (adaptive list/detail, captions, sources, cost),
      reachable from the launcher screen; resume/reference past conversations if the plan says so.
- [x] D6 M4 memory tools (save/recall/forget on the existing memories table, confirmation and
      lock-screen rules) and export/import (format per PLAN.md).
- [x] D7 M5 camera in `:core:vision`: CameraX preview in the sheet, front/back switch, frames to
      Live at the planned rate/resolution, toolbar Camera button, media-sharing overlay, video cost.
- [x] D8 M5 screen: one-shot screen (assist data/screenshot from the session where possible),
      continuous screen sharing via MediaProjection (foreground service type, stop control),
      toolbar Share screen button, Proactive Video toggle.
- [x] D9 M6 device actions part 1: timers, alarms, reminders; open apps, links, maps.
- [x] D10 M6 device actions part 2: calls, SMS, share; media control and the device settings the
      plan lists. Runtime permissions requested only when a tool first needs them.
- [x] D11 M7 accessibility agent part 1 in `:a11yservice`: AccessibilityService, compact node-tree
      serialization for the model, actions (tap, type, scroll, back/home, open app) as tools.
- [x] D12 M7 part 2: every side-effecting step through the confirmation gate, a global stop that
      always works (notification + sheet), Acting presence drift toward the target, enable/explain
      screen in settings.
- [x] D13 M8 MCP client: Streamable HTTP client (check the current spec and whether an official
      Kotlin SDK fits; note the choice), server config in settings (URL, auth header in the key
      store), per-server tool allowlists, dynamic tool registration with side-effect/confirmation
      defaults, context update when the tool set changes. Tests against a fake MCP server.
- [x] D14 M9 onboarding in `:feature:onboarding` (keys, permissions, default assistant via
      Settings.ACTION_VOICE_INPUT_SETTINGS, cost caps), reusing the existing settings pieces.
- [x] D15 M9 settings polish per PLAN.md and a debug panel (Live events, tool calls, reconnects,
      costs).
- [x] D16 M9 release CI: signed tag builds (signing from GitHub secrets, never committed), GMS-free
      check kept, release notes. Document the secrets the user must add in README.

## Done earlier (night 2026-12-10, PR #1)
N1 scaffold · N2 API verification · N3 session state machine · N4 tools registry/dispatcher/gate ·
N5 Exa client + tools · N6 data layer · N7 LiveSession (kotlin-genai) · N8 sheet UI · N9 audio ·
N10 session controller · N11 assistant shell · N12 settings · N13 debug APK in CI · N14 Exa end to end.

## Decisions made overnight
- N1: compileSdk 37 minor 1 (`compileSdk { version = release(37) { minorApiLevel = 1 } }`): Compose
  BOM 2026.12.00 (Compose 1.13.1) refuses to build against 37.0.
- N1: CI triggers on `pull_request` (any) and `push` to `main` only, so night pushes run once.
- N1: Android library modules use AGP 9 built-in Kotlin (no `org.jetbrains.kotlin.android`).
  `:core:live` and `:core:tools` are pure JVM modules so their tests run without the Android SDK.
- N1: gradle-wrapper.jar regenerated from the official 9.9.3 distribution (run 1's jar did not
  match the published SHA-256).
- N2 (details in docs/verify.md): kotlin-genai 2.5.0 Live works on the JVM with gemini-4-live
  (needs `HttpOptions(apiVersion = "v1beta")`), so N7 uses it behind our `LiveSession` interface.
- N2: "Think harder" from MINIMAL = new session at LOW/MEDIUM seeded with the transcript so far
  (server refuses resuming across the MINIMAL↔thinking boundary); LOW↔MEDIUM↔HIGH = resume with handle.
- N2: voice previews are generated on demand with a short Live session and cached per voice id.
- N3: state = main phase + overlays (tools by call id, confirmation, reconnecting, media sharing).
  Presence priority: Error > Confirm > Reconnecting > Connecting > UserSpeaking > Speaking > Acting >
  Searching > Thinking > Listening (voices win over background tool activity). Added `Hidden` for
  Idle/Ending. Tap-to-interrupt drops the rest of the interrupted model turn until turnComplete.
  An unexpected socket close while live = reconnect (resumption), while connecting = Network error.
- N4: side-effect tools get an injected optional `confirm_with_user` boolean so the model can force a
  confirm prompt even after "don't ask again this session". Locked + personal tool → ask to unlock
  (KeyguardManager) instead of hiding the failure. NON_BLOCKING error results are never SILENT.
  Tool presentation (General/Search/Acting) lives in :core:tools; :app maps it to the state machine.
- N6: usage rows keep monthly totals after history cleanup (FK SET NULL). Gemini audio priced per
  minute via 32 tokens/s, video via 258 tokens/frame at 1 fps; thinking tokens billed as output
  text; undetailed prompt tokens billed as text. Unknown models priced as gemini-4-live.
  API keys live in their own DataStore as AES-GCM blobs (Android Keystore key); undecryptable = unset.
  Room schema JSON (`core/data/schemas/`) is exported on CI builds only; commit it once a local
  Android build is possible.
- N7: `:core:live` depends on `:core:tools` (`api`) so the session speaks ToolCall/ToolResponse.
  `ResilientLiveSession` owns reconnects: GoAway → switch at next turnComplete or 3 s before the
  deadline; drops → retry 0.5/1/2/4 s with the handle; audio dropped while switching, tool
  responses/context updates queued. Close codes mapped per docs/verify.md. Test fixture
  `tool_call_session.jsonl` is a real recorded gemini-4-live session (audio trimmed).
- N8: presence shape = Morph between MaterialShapes polygons on a spring (0.8 / 380), rotation and
  breathing per state from a frame loop (`withInfiniteAnimationFrameMillis`, so tests freeze it),
  ±8% voice scale with 80 ms smoothing, Crossfade between still shapes when animator scale is 0.
  Simplified for now: Thinking's "wavy edge" is a fast spin only; Reconnecting's "wavy outline" is
  a breathing outline; Acting "drifts toward the target" is a slow drift rotation (no target
  coordinates exist yet). Toolbar icons are ImageVectors from Material icon path data (Apache-2.0)
  instead of the frozen material-icons artifact.
- N8: screenshot baselines are recorded on CI (x86) into `feature/sheet/src/test/screenshots/` and
  verified on every run. Re-record: run the CI workflow manually with `record_screenshots=true`,
  download the `screenshots` artifact, commit it. Test-only neutral green-grey colour schemes
  (the app uses dynamic colour).

- N9: Purple requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `setWillPauseWhenDucked(true)` and
  ducks itself to 30% when asked; transient or permanent focus loss pauses model output (kept in the
  buffer, mic stays open). Calls are detected from `AudioManager` mode changes (ringing, in call,
  VoIP in another app), which needs no phone permission, and end the session. Jitter buffer: 60 ms
  prebuffer, re-armed after an underrun or end of turn, 30 s cap (oldest dropped). Amplitude =
  RMS dBFS mapped -60..-3 dB → 0..1, one-pole 80 ms smoothing.
- N10: manual DI (`AppContainer` owned by `PurpleApp`), no Hilt/Koin: small, no reflection/KSP.
  `SessionController` (`:app/session`) owns one session at a time; Live input transcripts while
  Listening count as "user started speaking" (in case VAD events are absent). Up to 5 s of speech
  said while connecting is kept and sent once the session is up. Cost rows have no conversation id
  yet (history is milestone 4). Missing Gemini key = InvalidKey error with "add your key" text.
  Cap crossings show as the sheet notice. Exa tools are only registered when an Exa key is set.
- N11: the session is owned by `AssistantHost` (process-wide), not by the assistant window, so it
  survives hiding the window / locking ("like a call"); `SessionForegroundService` (microphone
  type) runs while the session isn't Idle. The platform requires a `recognitionService` in the
  voice-interaction metadata (VoiceInteractionServiceInfo), so a stub `RecognitionService` that
  always errors is shipped. ROLE_ASSISTANT is `requestable="false"` (PermissionController
  roles.xml), so the launcher opens `Settings.ACTION_VOICE_INPUT_SETTINGS` instead. Lock changes
  mid-session come from SCREEN_OFF (secure device → treated as locked) / USER_PRESENT broadcasts.
  Personal tools on the lock screen launch `UnlockActivity` (requestDismissKeyguard). Earcons are
  not built yet: earcon effects vibrate a click for now; tool start = haptic tick.
- N12: `GeminiCatalog` (`:core:live`, OkHttp) validates the Gemini key with `GET /v1beta/models`
  (also fills the Live model picker, filtered to `bidiGenerateContent`) and loads voices from
  `GET /v1beta/voices?type=prebuilt` (paged). Settings live behind a "Settings" button on the
  launcher screen (no navigation library yet). The Exa key is not validated yet (onboarding).
  Voice previews (short Live session per voice, docs/verify.md (c)) are not built yet.
- N13: debug APKs are signed with a committed, public debug keystore
  (`tools/signing/debug.keystore`, password `android`) and `versionCode` = GitHub run number, so
  each CI build installs over the previous one with `adb install -r`. Artifact: `purple-debug-apk`.
- N14: `ExaWiring` routes Exa source callbacks to sheet source cards (newest first, deduped,
  max 8, domain without `www.`) and Exa usage to the controller; the sheet shows the session's
  Gemini + Exa spend ("$0.004 this conversation", new optional `SheetUiState.cost`). Sources open
  in a Custom Tab, falling back to ACTION_VIEW.

## Decisions (auto run 1, 2026-12-10)
- D1a: earcons are synthesized by `tools/earcons/make_earcons.py` (+ `make_earcons.sh`, ffmpeg from
  nixpkgs) into `app/src/main/res/raw/earcon_*.ogg` (Vorbis, 48 kHz mono, peak -18 dBFS, ~200 ms:
  E5→A5 listen start, A5→E5 session end, double 1.4 kHz tick confirm, 330→220 Hz glide error).
  Played with SoundPool on USAGE_ASSISTANT / CONTENT_TYPE_SONIFICATION. `EarconPolicy`: silent when
  the setting is off, ringer is vibrate/silent, or a call is ringing/active (audio mode); volume 0.4
  while the model speaks ("ducked under speech"), else 1.0. The haptic click still fires with every
  earcon; haptic tick on tool start unchanged.
- D1b: voice previews: `VoicePreviewer` (`:core:live`) opens a Live session in the voice (no tools,
  no transcription, no compression), sends "Hi, I'm Purple. How can I help?", collects PCM until
  turnComplete (20 s timeout), caches it in `cacheDir/voice-previews/<voice id>.pcm`. Played with a
  static AudioTrack (`ClipPlayer`). "Play" button per voice in the picker; selecting stays separate.
- D1c: Exa key check is free: `POST /search {}` is authenticated before validation (valid key →
  400, bad key → 401), verified by `tools/verify/f_exa_key_check.py` (docs/verify.md (e)). Out of
  credits (402) may only show on the first real search.
- D1d: Thinking = wavy edge (16 waves, 3.5% radial, travelling) on the spinning clover;
  Reconnecting = wavy outline (10 waves, 4%) travelling around the circle. Radial displacement of
  the morph path resampled at 240 points (`PresenceMotionSpec.wavy`). Acting's "drift toward the
  target" still waits for target coordinates (D12). Baselines re-recorded on CI.
- D1e: CI uploads `room-schemas` and fails if `core/data/schemas/` differs from the committed JSON
  (skipped on screenshot-recording runs). Schema v1 JSON committed.
- D2: T3 Code protocol verified and documented in `docs/t3code.md`. Purple pairs like the official
  clients: pairing link (`…/pair#token=` or `t3code://pair?pairingUrl=`) → `POST /oauth/token`
  token exchange (scopes orchestration:read + operate only) → 30-day bearer in the Keystore store
  (`ApiKeyKind.T3_CREDENTIAL`, JSON with origin/token/expiry/server label). Reads use REST
  (`/api/orchestration/shell`, `/threads/{id}/transcript`), writes and push use the `/ws` Effect
  RPC socket (`launchThread`, `dispatchCommand message.dispatch queue_after_active`,
  `subscribeShell`). `/mcp` is not usable for paired clients (MCP-OAuth sessions only).
- D2: New threads copy the project's default model, else the newest thread's model + runtime mode
  (so they run like the user's own threads); title = first line of the request (≤60 chars).
- D2: T3 list/read tools are allowed on the lock screen (PLAN.md only requires unlock for sending
  and starting); send/start confirm (with a readable summary) and need unlock.
- D2: "needs an answer" = `pendingRuntimeRequest` with `blocking != false` (status `waiting` also
  appears at the end of every normal turn). Notices are only for threads the user read, messaged
  or started in this session; the `/ws` link is opened lazily and closed when the session ends.
  Announcements go to the model as a "[Purple system note]" text so it says them in its own
  words, and show as the sheet notice. QR scanning is not built (paste the link; the camera
  arrives with D7). "Forget this server" only deletes the local credential (revoking needs
  `access:write`, which Purple deliberately doesn't ask for).
- D2 tests: `:core:t3` (pure JVM) replays a recorded, sanitized session (`thread_round_trip.jsonl`
  from `tools/verify/t3_b_thread.py` + `t3_make_fixtures.py`: the user's real projects/threads are
  replaced by synthetic ones because the repo is public).

- D3: routing order wired/USB headset > LE audio headset > BT SCO > hearing aid > speaker
  (`AudioRouting`, never the earpiece). Bluetooth routes use `setCommunicationDevice` (mic follows)
  and the model voice switches to USAGE_VOICE_COMMUNICATION (track rebuilt, buffer kept); wired
  and speaker use the platform default + USAGE_ASSISTANT. Purple does not set MODE_IN_COMMUNICATION
  (the focus policy treats that mode as "someone else's call"). Route changes mid-session show as
  the sheet notice ("Audio moved to Buds").
- D3: headset/media button during a session (MediaSession, active only while the session runs):
  press while the model speaks/thinks = interrupt, while listening = end, never answers a pending
  confirmation. Long press / car voice button = system `VOICE_COMMAND` → `TalkActivity` starts a
  session (also used by the QS tile, the "Talk" launcher shortcut and the text share target; shows
  over the lock screen). Shared text/links are sent as the first message once connected.
- D4: `ConversationRecorder` writes on one ordered queue; the conversation row is created with the
  first recorded thing (sessions that never connected leave nothing). Turns = finished caption
  lines; title = first user line (≤60 chars); sources deduped; tool calls OK/ERROR/DECLINED/
  CANCELLED with results (≤20k chars); usage rows carry the conversation id once it exists.
  Retention cleanup runs at app start, after each session and when the setting changes; settings
  has the retention choice and "Delete all history…".

- D5: history screen in `:feature:history`: FTS prefix search (`eiffel tow` → `eiffel* tow*`, 200 ms
  debounce), list/detail side by side at ≥840 dp, one pane on phones; detail shows both sides,
  sources (Custom Tab), Gemini/Exa cost split, tool-call count, delete. Reached from the launcher
  ("History"). "Continue" was added later (PLAN.md "History").
- D6: memory tools `remember` (Creates → confirm), `forget` (Deletes → confirm; by words or id),
  `list_memories`; all need unlock (memory is personal). Memory list with "Forget" in settings.
  Backup file: `PURPLEB1` ‖ salt ‖ PBKDF2-HMAC-SHA256 iterations (600k) ‖ IV ‖ AES-256-GCM(gzip
  JSON v1) with the header as AAD; settings + memories + history (no keys, no T3 pairing, no
  thumbnails). Import merges (settings replaced, memories/conversations deduplicated). Passphrase
  ≥ 8 characters to export.
- D7: CameraX 1.7.0 (`camera-compose` `CameraXViewfinder`), bound to the window lifecycle (stops in
  the background as Android requires; no camera FGS type). Frames: RGBA analysis at ~720p →
  `FrameGate` (≤1 fps, skip frames whose 16×16 luma signature changed <2%, keep-alive every 10 s)
  → JPEG q70, longer side ≤768 px. Camera permission asked on first use via `PermissionActivity`.
  Layout simplified: viewfinder (55% height) above a small shape + captions instead of the shape
  overlaid on the viewfinder.
- D8: one-shot screen = assist text (AssistStructure, flattened ≤6000 chars) + screenshot captured in
  `onHandleAssist/onHandleScreenshot`, kept in memory for the session only, sent only through the
  `view_screen` tool (unlock needed), which marks "Screen shared". Continuous sharing: consent each
  time (`ScreenShareActivity`), the session service switches to `microphone|mediaProjection`, a
  ≤768 px virtual display feeds the same FrameGate; stop from the toolbar, the notification or
  the system. Proactive Video: chip in the sheet while camera/screen is shared; applied by
  reconnecting with the resumption handle and the new setup flag (unverified that the server
  accepts that change on resume: manual check).
- D9: timers/alarms via AlarmClock intents (skip UI), allowed on the lock screen and NOT confirmed
  (the user just said it; easy to undo) — a deliberate reading of "creates asks". Reminders:
  within 24 h a labelled alarm, later a prefilled calendar insert (user saves; needs unlock,
  confirms). open_app (launcher query, unique fuzzy match), open_url (https only, Custom Tab),
  navigate (`geo:0,0?q=`, any maps app).
- D10: find_contact / call (Calls → confirm; CALL_PHONE asked on first use, dialer fallback) /
  draft_message (SMS composer; the user sends) / share_to_app (share sheet or named app) /
  media_control (media key events) / set_volume / flashlight / do_not_disturb (opens policy
  access settings when not granted) / settings_panel. Contacts not found = "not visible to Purple"
  (Contact Scopes). Media, volume, flashlight work locked; the rest need unlock.
- D11/D12: `:a11yservice` (`PurpleAccessibilityService`, exported=false, no event handling; reads
  and acts only when a tool asks). Tree → compact text `[id] Role "label" (actions)`, layout
  containers skipped, ≤250 lines; ids map to the snapshot's node infos. Tools: read_screen, tap,
  tap_confirmed (Sends → confirm; plain `tap` refuses labels like send/pay/delete/call/share/
  post/buy…), type_text, scroll, phone_action (back/home/recents/notifications/quick settings).
  Every agent tool needs unlock. Global stop: red "Stop phone control" button in the sheet once
  the agent acted (and while Acting) + notification action; after Stop every agent tool refuses
  for the rest of the session and the model is told. Acting presence drifts up to 24 dp toward
  the node being acted on. Settings section explains + opens Accessibility / App info.
- D13: own MCP client on OkHttp (not the Kotlin SDK: it would add Ktor as a second HTTP stack for
  four calls). Initialize with 2025-11-25 (+ `Mcp-Session-Id`), stateless 2026-07-28 fallback
  when the server has no `initialize`; `MCP-Protocol-Version` header + `_meta` version on every
  request; JSON or SSE responses. Tools named `mcp_<server>_<tool>` (≤64), JSON Schema reduced to
  Gemini's subset; readOnlyHint → silent, destructiveHint → Deletes, else Sends (confirm); all
  need unlock. Per-server allowlist (null = all tools); auth header (bare token → "Bearer …") in
  the encrypted key store (`ApiKeyStore.setNamed`). Tools load at session start (5 s per server,
  failing servers skipped); editing servers mid-session rebuilds the tool set and sends a context
  update. No listening for `tools/list_changed`.
- D14: onboarding checklist (`:feature:onboarding`) on first run (`onboardingDone` false) and from
  "Setup checklist" on the home screen. Required: working Gemini key + microphone; everything else
  optional. "Assistant gesture" can't be detected, so the user ticks "It's on".
- D15: settings: language hint, thinking default, silence timeout (5/10/20/30/60 s/never),
  confirmations on/off (off = `SessionToolPolicy.skipConfirmations`; the model can still force a
  prompt), lock-screen scope (everything needs unlock = tools wrapped with lockScreenAllowed false),
  earcons, custom instructions, monthly total + cap, per-tool toggles. Debug panel: in-memory ring buffer (300) of Live events, tool calls with
  latency, usage tokens, reconnects, errors, costs; never persisted.
- D16: `.github/workflows/release.yml` on `v*` tags (GMS check, tests, signed `assembleRelease`
  from secrets `PURPLE_KEYSTORE_BASE64`, `PURPLE_KEYSTORE_PASSWORD`, `PURPLE_KEY_ALIAS`,
  `PURPLE_KEY_PASSWORD`, GitHub release with generated notes + sha256). Not dispatchable until it
  is on `main`; CI builds the minified release APK unsigned on every run instead. README documents
  the secrets.

## Decisions (next batch, 2026-12-10, branch `feat/next-batch`)
- B1: Google's built-in search tool is gone everywhere (setting, setup flag, capability fields,
  connector, verify scripts, docs). History DB v2 drops the conversation flag column with a
  manual `Migration(1, 2)` that rebuilds the table like Room's own migrations (copy kept columns,
  swap tables; `DROP COLUMN` failed on Robolectric's older SQLite), tested by `MigrationTest`;
  `1.json` is removed (a manual migration doesn't need it). Old backups import fine (unknown keys
  are ignored). Left on purpose: Exa's own Agent API field `output.grounding` (Exa's citations,
  unrelated to Google; `ExaClient`, its test fixture, `e_exa.py`, docs/verify.md), so
  `grep -ri grounding` finds only those lines and this note.
- B2: `copy_to_clipboard(text)`: `ClipboardManager.setPrimaryClip` (plain text, label "Purple"),
  ≤100k characters, text kept exactly (no trimming), works on the lock screen, never confirms.
  Android shows its own "copied" toast.
- B3: thinking: settings default gains High. Split button: main part = toggle between the default
  and one level above it (same as the old toggle), arrow = menu of Low/Medium/High from the
  capability profile (none for unknown models). Reply length per level lives in
  `SetupBuilder.replyLength`; `changeThinking` takes the new instruction: reseeded sessions start
  with it, resumed ones (Low↔Medium↔High) get a `contextUpdate` with it queued right after setup
  (the resumed server session would otherwise keep the old one). Lock/tool context updates now
  rebuild the instruction for the level in effect, not the configured default. No
  `maxOutputTokens` exists anywhere. After rebasing onto text mode (PR #5): `TEXT_MODE` no longer
  says "go a little longer" (the level's length rule applies), and `setTextMode` rebuilds the
  instruction for the level in effect.
- B4: Continue: `SessionController.start(continueConversation = id)`; `HistoryStore.prior(id)`
  loads turns + source URLs; `ResilientLiveSession(initialSeed = …)` seeds the first connection
  only; `CaptionLog(prior = …)` shows earlier lines and includes them in later reseeds (newest
  turns up to 60k characters) without recording them again; `ConversationRecorder(continuing =
  id, knownSources = …)` appends. Retention and list order use `COALESCE(endedAt, startedAt)`.
- B6: `weather` (`:core:tools/weather`): Open-Meteo forecast + geocoding, no key, OkHttp GETs.
  Args `place?`, `days` 1–16 (default 3), `hours` 1–48 (default 12). Returns place label, current
  (temperature, feels like, conditions from WMO codes, wind, humidity, precipitation, daylight),
  hourly (HH:mm) and daily (weekday date, high/low, precipitation and chance, sunrise/sunset), all
  as spoken-ready strings with units. Units: imperial only for US/LR/MM locales, else metric
  (°C, km/h, mm); geocoding language = device language. Lock screen OK, no confirm, Search
  presentation. Without a place it uses `LocationTools.locate()` (`Result<WeatherPlace>`; the
  failure's message goes to the model with "Ask which place they mean").
- B7: `run_code` (PLAN.md "Code execution"): `CodeRunner` + `CodeTools` in pure-JVM `:core:tools`
  behind `JsEngine`/`JsIsolate`, unit-tested with a fake engine (timeout closes the isolate and
  keeps the engine, truncation, error mapping, reconnect after out-of-memory / dead sandbox, fresh
  isolate per call). `AndroidJsEngine` in `:app` maps the library's exceptions; console messages
  are collected with a 50 ms grace after the result (they arrive over IPC). Support is probed
  once per process (3 s cap, not cached on timeout).
- B8: `get_location` (user's answers 2026-12-11: precision = whatever the user grants; lock screen
  = the user's choice, so a setting, off by default; public Nominatim). `:core:tools/location`:
  `LocationSource`, `NominatimClient` (Mutex, 1 s spacing, 32-entry cache keyed by ~10 m / ~1 km
  cell), `LocationTools` (tested with MockWebServer and a fake source). `:app`:
  `AndroidLocationSource` (permission dialog asks fine + coarse and accepts either; never prompts
  while locked), the `locationOnLockScreen` setting (DataStore, backup, settings switch) wraps the
  tool with `requiringUnlock()` when off, and the weather tool's "here" checks it too.
- B9: formatted text in text mode (user: yes). Live native audio can't put markdown in its
  transcript, so it's a tool: `show_formatted` (`:core:tools/display`), a markdown parser in
  `:core:live/text` (pure JVM, tested), `FormattedText` in the sheet, `CaptionLog.addFormatted`
  (a finished model line, recorded to history). `SetupBuilder.FORMATTED` is added in text mode at
  Medium/High when the tool is enabled. New baseline `sheet_text_mode_formatted`.
- The earlier question "thinking escalation reseeds instead of resuming, OK?" is settled: the
  user's brief for this batch builds on it.

## Decisions (2026-12-11)

- Settings → Advanced → System prompt (user): the main prompt is an editable template with
  placeholders `{reply_length}`, `{now}`, `{lock_state}`, `{text_mode}`, `{memories}`
  (`SetupBuilder.Slot`). Empty slots collapse; a left-out placeholder drops that part. Custom
  instructions stay separate and are always appended. Stored as `Settings.systemPrompt` (null =
  `SetupBuilder.DEFAULT_PROMPT`, which renders exactly the earlier prompt); in backups. Tool
  declarations go to Gemini in the setup's `tools`, not the prompt, so they have no placeholder.
- Voice captions: a ~4-line scrollable strip of the whole conversation that follows new lines
  unless scrolled up (was: last 3 lines, truncated).

## Decisions (T3 full control, 2026-12-11)

- T3 tools (user: "make it possible to do all that"): `t3_answer` (approve/decline with feedback, or
  answer questions in order; options matched by label), `t3_stop_thread`, `t3_archive_thread`,
  `t3_delete_thread` (Deletes), `t3_configure_thread` (model, effort, runtime mode, plan mode),
  `t3_list_models`; `t3_start_thread` takes model, effort, runtime mode, plan first and a new
  worktree (base, branch, from origin); `t3_read_thread` adds branch, worktree, PRs, files changed,
  recent messages and what a waiting thread asks; threads resolve by id too. Every change confirms.
- Not done: unarchive (archived threads aren't in the shell), choosing a worktree that already
  exists, listing branches, full diffs (files + line counts only), PR actions.

## Stubbed / not started (outside N1–N14)
- Launcher shortcuts "Camera" and "Screen" (PLAN.md entry points) are not added; only "Talk".
- Share target takes text/links only (images would need a vision path into the first turn).
- QR scanning for T3 pairing (paste the link).
- `AndroidKeystoreCipher` is only exercised on a device (JVM tests use a software AES-GCM cipher).

## Needs a manual check on the phone (no device overnight)
- Install the CI debug APK; Settings → Gemini key → "Key works", model + voice lists load.
- "Talk" on the launcher: mic → model → speaker loop, barge-in (talk over the model), tap the
  shape to cut it off, captions both sides, ends after 10 s of silence.
- Default assistant: Purple appears under Digital assistant app (stub RecognitionService
  accepted); assistant gesture / long-press power opens the sheet over the current app; tap
  outside hides it and the session continues (notification Mute / End work).
- Foreground service (microphone type) starts from the assistant window on Android 14+ without a
  background-start error; session survives screen lock; lock-screen session hides personal tools
  (none exist yet) and Exa search still works.
- AEC: the model's own voice must not trigger barge-in on the speaker (VOICE_COMMUNICATION +
  AcousticEchoCanceler). Audio focus: music ducks during the session; an incoming call ends it.
- Exa: "search the web for …" shows source cards; tapping opens a Custom Tab in Vanadium; the
  sheet shows "$0.00x this conversation".
- Reboot persistence of the assistant role and mic permission (GrapheneOS).
- Earcons: audible on the assistant stream at a sensible level, silent on vibrate/silent and in a
  call, quieter while the model talks. Voice "Play" previews in settings (first tap ~3 s, then
  cached). Exa key status after saving.
- T3 Code: Settings → paste a `t3 pair` link (through the Cloudflare tunnel URL) → "Paired with
  nisha · Connected · N projects". By voice: "what are my T3 threads doing", "read the latest reply
  in <thread>" (card in the sheet), "tell <thread> to …" (confirm chip), "start a thread in <project>
  to …"; stay in the session and hear "<thread> finished". Check the `/ws` upgrade works through the
  Cloudflare tunnel (wss).
- Audio routing: BT headset (SCO and LE audio) mic + speaker, wired headset, switching mid-session
  ("Audio moved to …"), music ducking still fine on the voice-communication usage. Headset button:
  press interrupts / ends; long-press or car voice button starts Purple (VOICE_COMMAND).
- QS tile, "Talk" shortcut, sharing a link into "Ask Purple".
- History: a conversation appears after a session with turns, sources, cost; search; retention.
- Memory: "remember that I prefer metric" → confirm chip → in settings; new session knows it.
  Backup export → import on a fresh install.
- Camera: viewfinder, front/back, the model describes what it sees; camera stops when Purple goes
  to the background. Share screen: consent dialog, model sees the screen, Stop from notification.
  view_screen after invoking over an app (needs "Use text from screen"/"Use screenshot" on in the
  assistant settings). Proactive Video toggle (check the reconnect accepts it).
- Device tools: timers/alarms in the GrapheneOS Clock, calendar reminder, open apps, maps (geo:)
  with Organic Maps or similar, calls (CALL_PHONE prompt), SMS draft, share to Signal, media keys,
  volume, flashlight, DND access flow, Wi-Fi/BT panels. Activity launches while the sheet is
  hidden may be blocked by background-activity-start rules.
- Phone control: enable via restricted settings + Accessibility; "open Signal and tell Ana I'm
  late" → taps without asking, Send asks; Stop button works mid-task.
- MCP: add a server with a token, tools list/allowlist, a read tool runs silently, a write tool asks.
- Onboarding on a fresh install; settings toggles take effect next session.

### Next batch (feat/next-batch)
- run_code: "what's 17.5% of 2,340", "how many days until 24 June", "convert 250 euros to złoty"
  (search for the rate, then compute), "how many words in this text": the model calls run_code
  (debug panel) and answers exactly. Works on the lock screen. Ask for an endless loop ("run
  while(true){}"): it stops after 5 s and Purple says so; the next calculation works. Check
  the WebView on the phone (Vanadium's WebView on GrapheneOS) supports the sandbox: if it
  doesn't, run_code is absent from the tool list (debug panel / per-tool toggles still list it).
- Weather: "what's the weather in Kraków", "will it rain tomorrow in Gdańsk", "weather this
  weekend in Berlin": metric units, sensible conditions; works on the lock screen. "What's the
  weather" with no place uses the phone's location (named in the answer); locked with "Location
  on the lock screen" off, it asks for a place or an unlock.
- Location: "where am I?" the first time → Android's location dialog (choose precise, then later
  try approximate in Apps → Purple → Permissions); precise answers with the street, approximate
  with the town. Deny → Purple says location isn't allowed and where to allow it. Location off in
  quick settings → "location is turned off". GrapheneOS with approximate only and network
  location off → the "no network location source" message. Indoors with no GPS → a fix within
  ~20 s or "couldn't get a fix". Locked: off by default (asks to unlock); turn on Settings →
  "Location on the lock screen" and it answers locked. Also check it works while the assistant
  sheet is over another app (foreground location access).
- Formatted text: text mode at Medium or High, ask "steps to make pancakes", "compare km and
  miles for 5, 10, 21 km in a table", "a Kotlin function that reverses a string": a card with a
  list / table / code block appears, plus a short sentence. At Fast/Low or in voice no cards.
  History shows the card as its markdown source.
- Google search removal: after updating from an older build, history still opens (DB v1 → v2
  migration keeps every conversation); Settings has no Google search line; web questions still
  use Exa with source cards.
- Clipboard: "copy that answer" / "copy the number" / "copy the link" → Android's "copied" toast,
  paste in another app gives exactly that text; also works from the lock screen.
- Thinking: Settings → Thinking by default → High; a new session starts at "Think: high" and gives
  long answers. Sheet split button: tap = one level above the default and back; the arrow opens
  Low / Medium / High with a tick on the active one; each pick reconnects. Listen for the length
  change right after a switch, especially Low → Medium → High (resumed session + context update:
  check the server applies the new instruction). No markdown or read-out symbols at High. In
  text mode, the reply length also follows the level, and switching level keeps text mode.
- Continue: History → a conversation → Continue: the sheet opens with the last lines of that
  conversation, the model remembers it ("what did we decide?"); afterwards the same history entry
  has the new turns, sources and a higher cost, and it moved to the top of the list. Long
  conversations (many turns) still connect. Try Continue while a session is already running
  (the running one is shown).

### Agent experience + sub-agent (feat/agent-experience, 2026-12-11)
- Language: a fresh install (or a phone that never saved a language) speaks English even when
  you speak Polish to it; Settings → Advanced → Language `pl-PL` makes it speak Polish; empty
  follows you. The language field is gone from "Conversation".
- Phone control: "open Signal and read me the last message from Ana" (open_app, not the home
  screen); in a long chat, ask it to tap a message after a new one arrived (the right one gets
  tapped). Pull down the shade and ask "what notifications do I have on screen" via read_screen:
  it must read the shade, not the app under it. Search in an app with no search button (type with
  submit). A greyed-out button: it says it's disabled instead of tapping. Check `@x,y` taps land
  where read_screen says (x/y accuracy on the real phone is still unverified).
- Sub-agent: Settings → Sub-agent → pick an API, model, key. Ask Purple for a long phone task
  ("in Settings, turn on dark theme and set the screen timeout to 2 minutes"): it says it's on it,
  keeps talking, the presence acts while the helper works, and the report comes back. Taps the
  helper marks tap_confirmed still show the confirm chip; Stop phone control stops the helper.
  Try each API style once (Chat Completions, Responses, Anthropic); a wrong key reports the
  API's error.

## Questions for the user
- None open. (Location and formatted-text questions answered 2026-12-11, see B8, B9.)

## Run log
- Auto run 1 (2026-12-10 11:29): opened draft PR #2; D1–D16 built, each pushed and checked on CI
  (two transient Gradle plugin-portal failures on CI were re-runs). Release workflow can only be
  dispatched once merged to main.
- Run 1 (2026-12-09 ~23:00): wrote the N1 scaffold but hit an API rate limit before committing.
- Run 2 (2026-12-10 00:13): committed N1 scaffold, fixed compileSdk 37.1 + wrapper jar, CI green.
  N2 verify scripts + docs/verify.md done. N3–N8 done, each green on CI (GitHub Actions is the
  source of truth; `:core:live` and `:core:tools` tests also run locally on aarch64 with
  `nix shell nixpkgs#jdk21 -c ./gradlew :core:live:test :core:tools:test`).
  Next run: everything in the task list is done; see "Stubbed / not started" for what's next.
- Run 1 of 2026-12-10 (07:22): N9–N14 done, each green on CI. Pure audio logic and the Gemini
  catalog client also run locally (`:core:audio` pure files via a scratch JVM project; `:core:live`
  with `nix shell nixpkgs#jdk21 -c ./gradlew :core:live:test`). Next: manual phone pass (list
  above), then milestone 4 (history & memory) or earcons / audio routing.
