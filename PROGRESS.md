STATUS: ALL_DONE

# Overnight progress

Handoff file for sequential agent runs (see PLAN.md for the spec). Newest notes at the bottom of
each section.

## Tasks (in order)
- [x] N1 Scaffold: Gradle Kotlin DSL + version catalog, modules from PLAN.md "Architecture"
      (`:app`, `:core:live`, `:core:audio`, `:core:vision`, `:core:tools`, `:core:data`,
      `:feature:sheet`, `:feature:history`, `:feature:settings`, `:feature:onboarding`,
      `:a11yservice`), applicationId/namespace `io.github.first_uninteresting_username.purple`,
      minSdk 34, Compose + Material3 1.5.0, GitHub Actions CI (build, unit tests, lint) with a step
      that fails if any `com.google.android.gms` / `com.google.firebase` artifact is in any
      dependency graph. Short README pointing to PLAN.md.
- [x] N2 VERIFY via the real APIs (scripts under `tools/verify/`, results in `docs/verify.md`,
      keys from ~/purple-night/keys, never printed):
      (a) can `gemini-4-live` combine Google Search grounding with function tools in one session;
      (b) can `thinking_level` change mid-session (send_context_update or otherwise) or does it
      need a reconnect with a resumption handle;
      (c) does `GET /v1beta/voices` return preview/sample audio;
      (d) does `googleapis/kotlin-genai` Live connect/stream/tool-call work on the JVM (with
      `gemini-4-live`), and what it lacks vs the raw protocol;
      (e) Exa: `lite` search latency, `/contents`, Agent `effort: minimal` latency and returned
      cost fields.
- [x] N3 `:core:live` session state machine (PLAN.md "Session state machine") + exhaustive unit tests.
- [x] N4 `:core:tools`: registry (schema, BLOCKING/NON_BLOCKING, side-effect class, lock-screen
      allowed, enabled), dispatcher, confirmation gate (per-session override, model-requested
      confirm), lock-state tool filtering + tests.
- [x] N5 Exa client + tools quick_search / search / read_url / research (Agent minimal), with
      MockWebServer tests and per-call cost accounting.
- [x] N6 `:core:data`: Room schema (conversations, turns, sources, tool calls, usage/cost,
      memories), DataStore settings, Keystore-backed key store, retention cleanup, cost tracker
      (Gemini usageMetadata × price table, Exa per call) + tests.
- [x] N7 `:core:live` LiveSession interface + kotlin-genai implementation (or raw WebSocket if N2
      says so), setup builder, capability profiles, resumption/GoAway handling, tested against a
      fake Live WebSocket server.
- [x] N8 `:feature:sheet` UI: presence shape composable (MaterialShapes + Morph, Soft & calm
      mapping, expressive springs, subtle amplitude reaction, reduced-motion cross-fade), captions,
      source cards, FloatingToolbar, confirm chip; Roborazzi screenshot tests per state.
- [x] N9 `:core:audio`: AudioRecord 16 kHz mono PCM (`VOICE_COMMUNICATION`, AEC/NS/AGC when
      available), AudioTrack 24 kHz output with a flushable jitter buffer (flush on interrupt),
      amplitude flow for the shape, audio focus (duck others, stop on calls). Pure logic (buffer,
      amplitude smoothing, focus decisions) test-first on the JVM; platform glue thin.
- [x] N10 `:app` session controller: maps `SessionSignal` → `SessionEvent`, runs `ToolDispatcher`
      on tool calls, feeds `CostTracker`, builds `SheetUiState`, silence timeout (PLAN.md "Overlay &
      session"), lock-state tool filtering via `send_context_update`. DI wiring (pick one, note it).
      Unit tests with a fake `LiveSession`.
- [x] N11 Assistant shell: VoiceInteractionService + VoiceInteractionSessionService (ROLE_ASSISTANT),
      the sheet hosted in the session window, foreground service (microphone type) with ongoing
      notification (mute / end), mic permission request. Launcher activity opens a minimal screen.
- [x] N12 Minimal key + model settings screen (Gemini key, Exa key, Live model, voice) backed by
      `:core:data`, enough to test on the phone. Full onboarding comes later.
- [x] N13 CI uploads a debug APK artifact on every PR push (debug-signed, installable with
      `adb install`). Add a "How to try it on the phone" section to the PR description and README.
- [x] N14 Wire Exa tools + source cards + cost display end to end through the controller
      (milestone 3 minus Google grounding, which waits on the user's quota answer).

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
- N2: Google grounding + functions assumed combinable (docs say yes) behind a per-model capability
  flag with a runtime fallback to "grounding disables other tools"; unverified because of quota.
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
  in a Custom Tab, falling back to ACTION_VIEW. Google grounding stays off (open question).

## Stubbed / not started (outside N1–N14)
- Empty modules: `:core:vision`, `:a11yservice`, `:feature:history`, `:feature:onboarding`.
- No history yet: sessions write usage/cost rows (conversation id null) but no conversation,
  turn or source rows; the sheet shows a running per-session cost instead.
- Earcons (synthesized OGGs) not built: earcon effects are a haptic click for now.
- Audio routing (BT SCO / LE audio / wired), headset button and QS tile entry points not built.
- Camera, screen sharing, Proactive Video, device tools (timers, calls, SMS…), memory tools,
  accessibility agent, MCP client: not started. Toolbar Camera / Share screen buttons do nothing.
- Voice previews, Exa key validation, full onboarding, history screen, debug panel: not started.
- `AndroidKeystoreCipher` is only exercised on a device (JVM tests use a software AES-GCM cipher).
- Room schema JSON is not committed (exported only during CI builds).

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

## Questions for the user
- The Gemini key's project has no Google Search grounding quota (Live closes with 1011 "exceeded
  your current quota"; REST generateContent with googleSearch → 429), while everything else works.
  Please check the project's grounding quota/billing, then run
  `tools/verify/run.sh a_grounding_tools.py` to confirm grounding + function tools in one session.
- PLAN.md says thinking escalation = "reconnect with resumption handle and new level". The server
  rejects that from MINIMAL to LOW/MEDIUM/HIGH ("Cannot resume session with a different model or
  thinking_level mode"). Built instead: new session seeded with our transcript (context is kept as
  text; audio nuance and earlier tool results only as transcript). OK?

## Run log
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
