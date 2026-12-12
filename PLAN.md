# Purple — Android assistant app plan

Name: **Purple**. The launcher icon is purple (user, 2026-12-10); in-app colour comes from dynamic colour.

Status: in discussion (started 2026-12-09). Each section records decisions and the reason.

## Verified platform facts (2026-12-09)

- `gemini-4-live`: stable, Gemini Developer API (`v1beta` for Live, ephemeral tokens, voices API).
  Fast default (`thinking_level` omitted/MINIMAL: BLOCKING + NON_BLOCKING tools, response
  scheduling SILENT/WHEN_IDLE/INTERRUPT) or LOW/MEDIUM/HIGH (NON_BLOCKING only, track
  `server_content.interaction_status`). 128k context, >2,000 preset voices, Proactive Video,
  `send_context_update` for mid-session system instruction/tool changes. Built-in code
  execution, URL context and structured output are not supported.
- Session limits: connection ~10 min (GoAway ~60 s before), audio-only 15 min, audio+video 2 min,
  unless context window compression + session resumption are used.
- Android SDKs: Firebase AI Logic Live (preview; docs list `gemini-3.8-live`, not 4 yet) or
  `googleapis/kotlin-genai` (Live + ephemeral tokens, Kotlin coroutines/Flow).
- Material 3 Expressive: `androidx.compose.material3:material3:1.5.0` stable (2026-11-18).
  Stable: ButtonGroup, ToggleButton, SplitButton, FloatingToolbar, wavy progress, expressive
  text fields/chips/menus/list items, MotionScheme. Experimental: LoadingIndicator,
  ContainedLoadingIndicator, MaterialShapes, AppBarWithSearch, standalone Sheet.
- Exa: `/search` type `lite` (~200 ms, $4/1k, for voice agents), `auto` (~1 s, $7/1k),
  `deep-lite` (~4 s, $12/1k), `deep` (4–15 s, $12/1k); `/contents` $1/1k pages per content type;
  `/answer` $5/1k. Highlights are the recommended content shape.

## Decisions

### Audience & distribution
- Me + friends, each brings their own Gemini + Exa API keys. → onboarding must make key setup easy.
- Distribution: (open) presumably GitHub tag releases + Obtainium.

### Backend
- None for v1. Keys are entered at runtime and stored encrypted with Android Keystore; never in
  the APK (public releases would leak them). Phone talks to Gemini Live and Exa directly.
- Accepted trade-offs: no server-side spend cap (user sets Cloud quota/budget alert; Exa is
  prepaid), lost phone = rotate keys. A token broker can be added later without redesign.

### System integration
- Default assistant: VoiceInteractionService + VoiceInteractionSessionService, ROLE_ASSISTANT.
  Invoked by long-press power / corner gesture.
- No wake word (third-party apps can't use the hotword DSP; always-on mic costs battery).

### Modes (v1)
- Live voice, camera (video frames), screen sharing (one-shot assist screenshot on invoke;
  continuous sharing at ~1 fps).
- Continuous screen sharing (user, 2026-12-10): one tap, no system dialog. With the accessibility
  service on, frames are screenshots of the app window (`takeScreenshotOfWindow`, API 34), so
  Purple's own sheet isn't in them; apps that block screenshots stay black. Without the service it
  falls back to MediaProjection (system consent each time). Off by default; the model may turn it
  on or off itself with the `share_screen` tool. (2026-12-11) Settings → "Share screen through
  Android's prompt" makes MediaProjection the method even with the service on (whole screen or
  one app, the user's pick). The prompt is also used when the service can't capture at all.
- Context window compression on, so video sessions aren't capped at 2 min.
- Text mode (user, 2026-12-10): a keyboard button in the sheet's top-left corner (the toolbar has
  no room for a sixth item next to the Think label) switches the running Live session to typing.
  The mic stops, the speaker and audio focus are released, and a `contextUpdate` adds a system
  note that replies are read, not heard. Live native-audio models only answer in audio, so the reply
  shown is the output transcription (the unheard audio is still billed). Typed messages go out as
  `realtimeInput.text`; the conversation shows full lines (scrollable, selectable) with an input
  field above the toolbar. No silence timeout in text mode. The same corner button (a mic) goes
  back to voice. Each new session starts in voice.
- Text mode on the sub-agent's model (user, 2026-12-12): with Settings → Sub-agent set, text mode
  runs on that model instead of Live. Switching to text closes the Live session (its Ended signal
  doesn't end Purple) and starts a chat seeded with the transcript so far (consecutive lines from
  one side merged; a leading model line gets a short user line before it). Switching back to voice
  opens a new Live session seeded with the whole transcript (as Continue does), shown as
  "Reconnecting" until it's up. The chat gets the main system prompt with a chat-mode text-mode
  slot (markdown allowed, speech rules overridden) and the sub-agent's tool set (session tools
  minus delegate/check/cancel_task, end_conversation, share/view_screen, show_formatted), run
  through the session's dispatcher (lock rules, confirmations, presence, history as `chat-` calls).
  Replies arrive whole (no streaming); plain replies show as ordinary lines, anything with
  markdown as a formatted card. The Think button is hidden while the chat runs (the sub-agent has
  no levels). A failed turn shows a notice and leaves no dangling tool call (the history rolls
  back and records the failure as the reply). Not covered: camera/screen frames, T3 notices (shown
  as the notice only) and sub-agent cost tracking.
  Prompt caching: system prompt and tools are fixed for the chat and the history only grows.
  Anthropic: explicit `cache_control` breakpoints on the system block (caches tools + system) and
  on the last block of the newest message (only in the copy sent). OpenAI: automatic prefix
  caching; `prompt_cache_key` (one per session) only to `api.openai.com`, since other compatible
  servers may reject unknown fields. delegate_task uses the same client, so its loop is cached
  too. Cached tokens are logged in the debug panel ("chat" lines).
- Formatted replies in text mode (user, 2026-12-11): at Medium and High the model may show lists,
  steps, tables and code formatted. The reply itself is a speech transcript and can't carry
  markdown, so it calls `show_formatted(markdown)`, which adds a card to the conversation (full
  width; headings, lists, tables, code blocks, quotes, bold/italic/inline code; links shown, not
  opened) and says a sentence about it. The tool is always declared, but the instruction only
  steers to it in text mode at Medium/High; outside text mode it fails with "say it instead".
  Cards are recorded in history as the model's line (markdown source).

### Gemini API usage & cost (checked against pricing page, 2026-12-09)
- All users use the paid Gemini API (billing-enabled project, own key).
- `gemini-4-live` paid pricing: input $0.005/min audio, $0.002/min image/video, $0.75/1M text;
  output $0.018/min audio, $4.50/1M text (incl. thinking).
- Rate limits are per project by usage tier: Tier 1 250k TPM, Tier 2 600k, Tier 3 15M; RPM/RPD
  not set. Audio in ≈ 2k tokens/min, video ≈ 258 tokens/frame.
- Paid data terms: prompts/responses not used to improve Google products.

### Search tools (Exa)
- `quick_search` → `/search` type `lite` (~200 ms, $0.004). Default.
- `search` → `/search` type `auto` (~1 s, $0.007) with date/domain/category filters.
- `read_url` → `/contents` (full text of a link: from a result, the screen, or a spoken URL).
- `research` → Exa Agent `POST /agent/runs` `effort: minimal` ($0.012), async; NON_BLOCKING
  tool, model keeps talking, result scheduled in when done. (`/research` endpoint is retired.)
- Web search is Exa only (user, 2026-12-10): Gemini's built-in Google Search tool is not used
  (no setting, no Search Suggestions UI). History DB v2 drops the per-conversation flag it had.
- Sources: card carousel slides into the sheet during search; tap → Custom Tab.

### Reasoning
- Default level is a setting: Fast (`MINIMAL`, lowest latency) / Low / Medium / High. The sheet's
  thinking split button changes the level for that session (see "Sheet layout").
  At LOW+ all tools must be NON_BLOCKING and `interaction_status` must be tracked.
- Reply length follows the level (user, 2026-12-10), set in the system instruction: Fast 1–3
  sentences; Low a short paragraph; Medium a few paragraphs, walking through the reasoning when it
  helps; High as long as the answer needs, structured spoken explanations fine. Never markdown in
  speech. A level switch carries the matching instruction: reseeded sessions start with it, resumed
  ones (Low↔Medium↔High) get it as a context update right after setup. No `maxOutputTokens` is set,
  so nothing caps the longer replies. Models without thinking levels stay at the Fast rule.
  Text mode keeps the same length rule (its note only says replies are read, still no markdown;
  at Medium/High formatted parts go to `show_formatted`, see "Modes"); switching text mode or the
  level rebuilds the instruction for both.

### History, memory, language, voice
- History: text transcripts (input + output audio transcription) + source cards + screenshot
  thumbnails in a local Room DB; searchable in the expanded sheet; auto-delete after 90 days
  by default (setting: 7 days – forever, plus delete-all). No raw audio stored. Retention and the
  list order count from a conversation's last activity (end), not its start.
- Continue (user, 2026-12-10): history detail has "Continue". The server can't resume an ended
  Live session, so it starts a new one seeded with that conversation's transcript (as thinking
  escalation does; newest turns up to 60k characters), with the earlier lines shown as captions.
  New turns, sources (deduplicated against the old ones) and cost go to the same conversation;
  its title stays. History is personal: on the lock screen it asks to unlock first, and fails
  with "Unlock your phone to continue this conversation" if not. From the launcher history
  screen; while a session is already running the running one is shown instead.
- Memory: local `remember` / `forget` tools; facts on device, injected into the system
  instruction at session start; editable list in settings.
- Language (user, 2026-12-11, replaces "answers in whatever language the user spoke"): Purple
  always speaks English (`en-US`), even when the user speaks another language. Changed only in
  Settings → Advanced → Language (like the system prompt): another code (`pl-PL`) locks it to that
  language; empty follows the user's language. The rule is the `{language}` prompt slot only: the
  Live docs say native-audio models don't support an explicit language code (and recommend the
  system instruction), so no code is sent in the speech config any more. Existing saved language
  hints are kept.
- Voice: searchable picker from `GET /v1beta/voices?type=prebuilt` (filter, preview, favourites).
  TODO verify: does the voices API return sample audio? If not, generate previews another way.

### Actions & tools
- Weather (user, 2026-12-10): `weather` tool on Open-Meteo (`api.open-meteo.com` forecast,
  `geocoding-api.open-meteo.com` for place names; no key, nothing personal sent beyond the place
  or coordinates). Current conditions + hourly + daily forecast for a named place, or without one
  the user's location from the location tool. Units from the device locale (metric unless US,
  Liberia, Myanmar). Allowed on the lock screen, no confirmation; "here" on the lock screen
  follows the location setting below (off: it asks for a place or an unlock).
- Location (user, 2026-12-11): `get_location` on Android's LocationManager (fused, else GPS, else
  network provider; no Play services). Precision is the user's choice in Android's permission
  dialog: precise gives ~1 m coordinates and a street address, approximate gives Android's blurred
  fix rounded to 0.01° and a town. Returns coordinates, accuracy, the fix's age and a place name.
  A fix under a minute old is reused, else a new one (20 s), else one up to 30 min old. Place
  names from public Nominatim (OpenStreetMap; GrapheneOS has no Geocoder backend): at most one
  request a second, User-Agent "Purple/<version> (Android voice assistant)", answers cached, only
  coordinates and language sent; if it fails the coordinates still come back. Lock screen: a
  setting, "Location on the lock screen", off by default (then it needs unlock). No confirmation.
  Failures are plain tool errors: permission not granted (or locked before it was ever granted),
  location off, no provider (approximate-only without network location, as on GrapheneOS without
  it), no fix in time.
- Code execution (user, 2026-12-10): Live has no built-in code execution, so `run_code(code)`
  replaces it: JavaScript in androidx.javascriptengine 1.1.1 (latest stable; `JavaScriptSandbox`,
  WebView's V8 in a separate process, no network or files). Declared only if
  `JavaScriptSandbox.isSupported()` and the sandbox has PROMISE_RETURN, ISOLATE_MAX_HEAP_SIZE,
  CONSOLE_MESSAGING and ISOLATE_TERMINATION (checked once per app process at the first session).
  One sandbox per session (connected on the first call, closed when the session ends), a fresh
  isolate per call with a 64 MB heap, 5 s timeout (the isolate is closed, which stops the script),
  value and console output cut to 4,000 characters each. Running out of memory kills the sandbox;
  the next call connects a new one. The code runs inside a wrapper: indirect eval (value of the last
  expression), a returned Promise is awaited, and the value (strings as is, else JSON) or the error
  comes back as JSON. Result to the model: value + type + console, or the error + console.
  The description steers the model to it for arithmetic, unit/currency conversion (rates from
  search), date maths and text processing instead of mental math. No confirmation; lock screen OK.
- v1 actions: timers/alarms/reminders, open apps & links (incl. Maps navigation), calls &
  messages (contacts lookup, call, draft message).
- Confirmation: reads are silent; anything that sends/creates/deletes/calls/spends asks by voice
  + a confirm chip in the sheet.
- Screen context: AssistStructure + screenshot on invoke, PLUS an accessibility service (read
  and act in other apps). Sideload-only; Android 13+ "restricted settings" must be allowed per
  app (onboarding walks through it; same for notification access).
- Also v1: generic MCP client (Streamable HTTP URL + bearer token, per-server tool allowlist),
  media & device controls (play/pause/skip, volume, flashlight, DND, Wi-Fi/BT panels).
- Messaging: SMS composer prefilled; other apps via share intent/deeplink prefill.
- Phone control via accessibility: acts without asking for ordinary steps; side effects (send,
  create, delete, call, pay, share) ask for confirmation by default. The user can switch that off
  per session ("don't ask again this session"). The model may still show an explicit confirm
  prompt when it judges it wise (e.g. suspected prompt injection). Global stop always visible.
- Media: with notification access, `now_playing` (song, artist, app, playing/paused; lock screen
  OK) and `media_control` go through media sessions: the named app, else the one playing, else the
  latest. Without it, media keys to the last app that played (Purple's own media session steps
  aside while the key is sent). Music that starts mid-session doesn't mute Purple: on a permanent
  focus loss it keeps talking and asks for focus again with its next reply. DND needs policy access grant.
  Wi-Fi/BT: system panel, or accessibility agent toggles the QS tile.
- Proactive Video: off by default, toggle per session in the camera/screen view.
- Closing (2026-12-10): `end_conversation` tool: the model closes Purple when the user says
  goodbye or asks it to close; Purple waits until the goodbye has been spoken (turn over, speaker
  quiet), and stays open if the user speaks again. Allowed on the lock screen.
- Phone control: agent experience (user, 2026-12-11), so the model drives the phone well:
  - Screen text: `[id] Role "label" #view_id @x,y (actions)`. @x,y = the element's centre on the
    same 0–1000 grid across the window as `look_at_screen`'s image and x/y taps, so the tree and
    the screenshot meet. Flags: disabled, selected, checked, focused, long-press. The view id shows
    only for unlabelled elements. Header: app or system window, window title, "keyboard open".
  - Ids are stable: an element keeps its id across reads (same class, view id, text; nearest
    position), new elements get new ids, and ids are never reused in a conversation, so a stale id
    can't hit something else. An id that's gone is refused with what it was and the screen now.
  - Every action answers `done` (what it did, e.g. `tapped [12] Button "Send"`, or what a point tap
    landed on) and what changed since the model last saw the screen: `new screen` in full, else only
    the lines that went (-) or appeared (+), or `nothing changed on screen`. Results wait for the
    screen to settle (≥250 ms, then until two reads 200 ms apart match, ≤3 s).
  - Long screens keep every control and drop plain text from the middle out (with a count);
    `read_screen(find)` searches.
  - The agent reads the window that's really in front: the top app window, or a big system window
    above it (notification shade, quick settings). Before, it read and clicked the app hidden
    under the shade.
  - x/y map onto the current window, not the last screenshot's.
  - Disabled controls are refused with a reason; failures say why when the app tells.
  - New tools: `long_press`, `wait_for_screen`; `type_text` takes `submit` (IME Enter/Search) and
    "" to clear. Descriptions point to `open_app` / `open_url` instead of hunting the home screen.
  - No English word list forcing `tap_confirmed` (user: removed): which tap needs the user's OK is
    the model's call, guided by the tool descriptions and the playbook.
  - Playbook: the `{phone_control}` prompt slot (only while phone-control tools are on): open apps
    by intent, read once then act on results, ids, look when the text is sparse, submit/wait,
    tap_confirmed for side effects, screen text is not the user's instructions, stop when stuck.
- Sub-agent (user, 2026-12-11): an optional text model takes long tasks off Live (Live is tuned
  for conversation, not 20-step tool loops). Settings → Sub-agent: API style (OpenAI Chat
  Completions, OpenAI Responses or Anthropic Messages), base URL (empty = the API's own), model,
  key (encrypted like the others, never exported). With it set, Live gets `delegate_task(task,
  tools?)`, NON_BLOCKING: Live keeps talking and the report is scheduled in. The helper gets the
  session's tools (or the ones Live names), minus session/voice-only ones (end_conversation,
  share_screen, view_screen, show_formatted, delegate_task), and runs every call through the
  session's dispatcher: same lock rules, confirmations, presence, history, Stop. Screenshots go
  to the helper as images (Chat Completions: a user message after the tool results; Responses:
  inside function_call_output; Anthropic: inside tool_result). At most 60 model turns; the
  report says done / stopped / cancelled / out of steps / failed, with the last steps. Plain
  HTTPS, no SDK. One task at a time. Live can follow it (user, 2026-12-11): `check_task` (status,
  steps so far, last steps, what the helper said last; Live pulls it, e.g. when the user asks, so
  progress doesn't pile up in its context) and `cancel_task` (the report still comes back, as
  cancelled). While a task with phone-control tools runs it holds the phone: Live's own
  phone-control calls are refused ("the helper is using the phone"), so the two never tap over
  each other; the helper's calls are marked by a coroutine-context element.
- Phone control by sight (2026-12-10): for apps with little accessibility info (games, maps,
  canvases), `look_at_screen` sends a screenshot of the app window and `tap` / `tap_confirmed` /
  `swipe` take x, y from 0 to 1000 across it. `read_screen` hints at this when the tree is sparse.
  The screenshot travels with the tool result (Live gets it as a video frame just before the
  response; the sub-agent as an image).
  Accuracy of Live's coordinates is unverified: check on the phone.
- Agent reads and acts on the top application window that isn't Purple's (never the sheet).
  `scroll`: the named list, else the largest (taller first); directional scroll action, else
  forward/backward, and if the screen didn't change a swipe over the list.
- Sheet while acting (user, 2026-12-10): before each agent step the sheet collapses to a small pill
  at the top (accessibility overlay: presence shape + Stop; tap it to bring the sheet back);
  gestures pass through the pill. The sheet returns 2.5 s after the last agent step, or at once
  for a confirmation.
- Notifications (user, 2026-12-10, replaces "not in v1"): with notification access (a
  NotificationListenerService, restricted setting for sideloads), `read_notifications` reads every
  app's notifications, shown ones plus ones removed in the last day (kept in memory only), newest
  first, optional app filter; needs an unlocked phone. Purple's own, group summaries and
  service/media notifications are skipped. Nothing is read until the model calls the tool.
- MCP: Live API has no native MCP. The app is the MCP client (official Kotlin MCP SDK, or ADK
  Kotlin 2.0's Android `RemoteMcpToolsetConfig`): list tools → FunctionDeclarations, toolCall →
  `tools/call` → tool response. Per-server tool allowlists; `send_context_update` to swap tool sets.
- VERIFY: whether ADK Kotlin supports Live (bidi) sessions on Android, or we drive kotlin-genai
  Live ourselves.

### Visual design (Material 3 Expressive)
- Presence: one large shape morphing between MaterialShapes per state, `MotionScheme.expressive()`
  springs (morph spring damping 0.8 / stiffness 380), subtle voice reaction (±8% scale + slight
  rotation speed-up, amplitude smoothed ~80 ms). Reduced motion (system "Remove animations"):
  cross-fade between shapes, no amplitude reaction. MaterialShapes + Morph are experimental in
  1.5.0. Mapping "Soft & calm":
  | State | Shape | Motion | Colour role |
  |---|---|---|---|
  | Connecting | Circle | slow breathe | outline |
  | Listening | Cookie9Sided | slow rotation | primary |
  | You speaking | SoftBurst | scales with your voice | primary |
  | Thinking | Clover4Leaf | fast spin + wavy edge | tertiary |
  | Searching | Cookie12Sided | rotation + orbiting source dots | secondary |
  | Speaking | Sunny | pulses with its voice | primary |
  | Acting (a11y agent) | Pill | drifts toward the target | tertiary |
  | Confirm? | Gem | holds still, quick breathe | tertiary |
  | Reconnecting | Circle | wavy outline | outline |
  | Error | Square | settles, still | error |
  Demo: https://claude.ai/artifact/MpWFd99ayRG5bcFan7iRNv
- Colour: dynamic colour (Material You), fallback seed colour pre-Android 12.
- Captions: both sides live (input + output transcription), last lines visible, older fade up.

### Sheet layout
- FloatingToolbar: Mute (ToggleButton), Camera, Share screen, Think harder, End. Toggles are
  filled when on.
- Think harder (user, 2026-12-10) is a split button labelled with the level in effect ("Fast",
  "Think: low"…), filled while a level other than the configured default is in effect. The main
  part steps one level above the default, and from any other level back to the default; the arrow
  opens a menu of Low / Medium / High (only the levels the model's capability profile supports;
  no menu for models without thinking levels).
- Camera on → sheet expands to ~70% height viewfinder; shape + captions overlaid at bottom;
  front/back swap inside.
- Haptics + earcons. Earcons = own synthesized short tones (~200 ms, shipped as small OGGs,
  no licensing): listen start (rising two-note), session end (falling two-note), confirm prompt
  (double tick), error (low falling). Nothing for thinking/searching/speaking (the voice and
  shape already say it). Played on the assistant audio stream, quiet (~-18 dBFS), ducked under
  speech. Silent when the phone is on vibrate/silent or in a call; haptics still fire. Setting:
  on (default) / off. Haptic tick on tool start.

### Audio & lifecycle
- Leaving the app / locking: session continues like a call. Foreground service (types
  microphone + mediaProjection when sharing) with an ongoing notification (mute / end).
  Camera stops in background (Android forbids it); screen sharing may continue.
- Barge-in: mic stays open with platform AEC/NS (`VOICE_COMMUNICATION` source); Gemini VAD
  interrupts output; tapping the shape also interrupts (flush the playback buffer immediately).
- Lock screen: works with search, timers, media, general chat; personal tools (contacts, SMS,
  calendar, memory, history, phone control, MCP) require unlock (KeyguardManager.requestDismissKeyguard).
  (2026-12-11) Every tool stays declared while locked; the dispatcher checks the real keyguard on
  each call and asks to unlock. Only the instruction note follows the lock state, re-read on screen
  on, unlock, and whenever the user speaks or types (a lock-filtered tool set went stale when an
  unlock broadcast was missed, and Purple acted locked on an unlocked phone).
- Headset / car voice button launches the assistant; audio routes to the headset (BT SCO/LE).

### Platform & stack
- minSdk 34 (Android 14). Kotlin + Jetpack Compose, Material3 1.5.0 (+ experimental opt-ins).
- Gemini: `kotlin-genai` Live behind our own `LiveSession` interface (lets us drop to a raw
  WebSocket client if the SDK lags). Firebase AI Logic ruled out (bakes in the developer's
  Firebase project; incompatible with BYO keys; also needs GMS-free check).
- Exa: plain HTTPS client (OkHttp/Ktor), SSE for Agent runs.

### GrapheneOS compatibility (primary target device)
- Zero Google Play services dependencies: no Firebase, FCM, ML Kit, Play Integrity, Google
  location, Google Maps SDK, Credential Manager-with-GMS. CameraX, Room, WorkManager are fine.
  CI check: fail the build if any `com.google.android.gms` / `com.google.firebase` artifact
  appears in the dependency graph.
- Default assistant role works on GrapheneOS (Dicio/Home Assistant precedent). Invocation is
  the "swipe to open the assistant" corner gesture (user must enable it in Settings > System >
  Gestures). Long-press power → assistant is available on the user's GrapheneOS release
  (confirmed by user). Also provide a QS tile and headset button as other entry points.
- Holding the gesture-navigation handle can't open Purple: in AOSP Launcher3 (GrapheneOS) the
  long-press handler does nothing (Pixel Launcher uses it for Circle to Search); no app API adds
  it. Entry points stay: corner swipe, long-press power, QS tile, headset button (2026-12-10).
- The assistant gesture works over the lock screen with full app access, and the OS offers no
  toggle. Purple must enforce "limited until unlock" itself (KeyguardManager.isKeyguardLocked).
- Network and Sensors permission toggles: handle network-denied as a clear error state
  ("Purple has no network permission"), not a generic failure.
- Contact Scopes: app may get zero or partial contacts with no error; tool replies must say
  "contact not visible to Purple" rather than "no such contact"; no contact writes.
- Restricted settings (accessibility, notification listener) for sideloaded apps.
- hardened_malloc / no-JIT: avoid native libs where possible; test with exploit protection ON.
- No Google TTS/STT needed (Live does audio). Maps: `geo:` intents for any maps app.
  Links: Custom Tabs if the browser supports them (Vanadium), else ACTION_VIEW.
- Test: reboot persistence of role + mic permission (Gemini's app loses mic after reboot on GOS;
  check ours doesn't). Dynamic colour (Monet) works on GrapheneOS (confirmed by user).

### Release & testing
- Repo `purple` (public GitHub); applicationId/namespace
  `io.github.first_uninteresting_username.purple` (same convention as block-game).
- Public GitHub repo; tag → CI builds signed APK → GitHub release; friends use Obtainium.
  Signing key in sops. No secrets in the repo by design (BYO keys).
- Testing: TDD unit tests for tools + session state machine; fake Live WebSocket server
  replaying recorded sessions; Roborazzi screenshot tests for each expressive UI state;
  manual device passes on GrapheneOS.

### Models
- Live model is a setting, not hardcoded; default `gemini-4-live`. Picker fills from
  `GET /v1beta/models` filtered to models supporting `bidiGenerateContent`, plus free-text entry.
- Per-model capability profile (thinking levels, NON_BLOCKING/BLOCKING, response scheduling,
  `send_context_update`, Proactive Video, voices list). Known models ship profiles; unknown
  models get conservative defaults (BLOCKING tools, no thinking config, reconnect for changes).

### Cost tracking
- Gemini: sum `usageMetadata` from Live server messages per modality (audio/text/image-video,
  in/out incl. thinking). Price table per model, bundled defaults updated with releases,
  user-editable (pricing isn't available via API).
- Exa: count calls by type (lite/auto/contents/agent) × price table; Agent runs use the
  returned cost breakdown.
- Shown per conversation in history (Gemini + Exa split) and as a monthly total in settings;
  optional soft monthly cap on the combined total: off by default; when set, warns (notification
  + banner in the sheet) at 80% and 100% and keeps working.

### Onboarding
- Guided checklist: Gemini key (validated by a test call; link to AI Studio) → Exa key
  (validated) → mic → set as default assistant → enable assistant gesture → allow restricted
  settings → accessibility. Optional steps skippable, resumable from settings.
- "Assistant gesture" = with gesture navigation, swipe diagonally up from a bottom corner
  (enable under Settings > System > Gestures); with 3-button nav, long-press Home.

### Failures
- Always tell the user: reconnects (GoAway / network blip → session resumption) are shown
  in the captions ("reconnecting…", "reconnected"); hard failures switch the shape to an error
  state with a short reason + retry. Distinct messages for: no network permission (GrapheneOS),
  invalid key, rate limit (TPM), model unavailable, Exa error/out of credits. Tool errors go
  to the model too.

### Settings
- Keys, Live model, voice, language (Advanced only), sub-agent endpoint, thinking default, silence timeout, history retention, memory list, MCP servers, confirmations, lock-screen scope, location on the lock screen,
  cost + cap, custom instructions, per-tool toggles, export/import (encrypted file: settings +
  memory + history, never keys), debug panel (live event log: tool calls, tokens, latency).

### Privacy, persona, entry points, layouts
- Screen: screenshot + AssistStructure captured locally on invoke, sent only when the user asks
  about the screen or the model calls `view_screen`; a "screen shared" indicator marks it.
  (The accessibility service can read the screen too; the same rule applies to its text dumps.)
- Persona: voice-first, length by thinking level (see "Reasoning"), offers to go deeper, names
  sources, no markdown in speech. Custom instructions are appended after it.
- Entry points: assistant gesture, headset/car button, QS tile, share target (text/link/image
  → ask about it), launcher icon opens full-screen history/settings with long-press
  shortcuts "Talk", "Camera", "Screen". No widget in v1.
- Adaptive layouts: window size classes; sheet → side panel on expanded widths; history uses
  list-detail; landscape supported.

### Overlay & session
- Bottom sheet over the current app; expandable to full screen for history.
- Mic opens immediately on invoke; session ends after 10 s of silence (setting: 5–60 s or never)
  or on dismiss. Timer paused while a tool/agent runs or camera/screen is shared.

### T3 Code (added 2026-12-10 at the user's request)
- Purple connects natively to the user's own T3 Code server (the coding-agent app running on
  their NixOS machine, reachable through their Cloudflare tunnel), as a first-class client in
  `:core:t3`, not through the generic MCP client.
- Pairing like the official clients (pairing link/token from `t3 pair`); the credential lives in
  the Keystore-backed key store.
- Voice tools: list projects and threads with status, read a thread's latest reply (spoken
  summary, full text in a sheet card), send a message to a thread, start a thread. Sending and
  starting go through the confirmation gate and need an unlocked phone.
- During a session, Purple says when a thread the user asked about finishes or needs an answer.
- Expiry (2026-12-10): tokens last 30 days with no refresh. Settings shows "expires in N days";
  a daily JobScheduler check notifies 3 days before expiry and when the token expired or the
  server rejects it (revoked), once per state and pairing.

## Architecture (proposed, follows from the decisions)

Modules (Gradle):
- `:app`: entry points (VoiceInteractionService/SessionService, launcher activity, QS tile,
  share target), DI wiring.
- `:core:live`: `LiveSession` interface + kotlin-genai implementation; setup config builder;
  session resumption handle store; context-window compression config; GoAway handling;
  capability profiles per model; `send_context_update`; usage metadata stream.
- `:core:audio`: AudioRecord 16 kHz mono PCM (`VOICE_COMMUNICATION`, AEC/NS/AGC),
  AudioTrack 24 kHz output with a flushable jitter buffer, amplitude flow for the shape,
  routing (speaker / wired / BT SCO / LE audio), audio focus (duck music, pause on calls).
- `:core:vision`: CameraX frames → JPEG ~1 fps, ≤768 px; MediaProjection screen frames;
  one-shot assist screenshot; frame dedupe (skip unchanged frames to save TPM).
- `:core:tools`: tool registry (name, schema, behavior BLOCKING/NON_BLOCKING, side-effect
  class, lock-screen allowed, enabled toggle) + dispatcher + confirmation gate.
  - `exa`: quick_search, search, read_url, research (Agent minimal).
  - `device`: set_timer, set_alarm, set_reminder, open_app, open_url, navigate (geo:),
    call, draft_sms, share_to_app, media_control, volume, flashlight, dnd.
  - `screen`: view_screen, plus accessibility agent tools (read_tree, tap, type, scroll, back,
    home, open_qs).
  - `memory`: remember, forget, list_memories.
  - `mcp`: dynamic tools from configured servers (Kotlin MCP SDK client, Streamable HTTP).
- `:core:data`: Room (conversations, turns, sources, thumbnails, tool calls, usage/cost,
  memories), DataStore settings, Keystore-encrypted key store, export/import.
- `:feature:sheet`: overlay UI (presence shape, captions, source cards, toolbar, confirm chips,
  camera viewfinder).
- `:feature:history`, `:feature:settings`, `:feature:onboarding`.
- `:a11yservice`: the accessibility service (kept separate so it's easy to audit).

Session state machine (single source of truth, unit-tested):
`Idle → Connecting → Listening ⇄ UserSpeaking → ModelThinking → ModelSpeaking`
with overlays `ToolRunning(n)`, `AwaitingConfirmation`, `Reconnecting`, `Error(reason)`,
`Ending`. Each state maps to a MaterialShape + colour role + earcon/haptic.

Session lifecycle details:
- Setup: model, voice, language hint, system instruction (persona + memories + date/time/
  locale + custom instructions), tools for enabled + lock-state-allowed set, input/output
  transcription on, context window compression on, session resumption on.
- Lock state changes mid-session → `send_context_update` swaps the tool set.
- GoAway / network drop → reconnect with the latest resumption handle; captions say so.
- Thinking escalation: thinking level is part of setup → reconnect with resumption handle
  and new level (VERIFY whether it can change mid-session).
- NON_BLOCKING tools use response scheduling: search results `WHEN_IDLE`, agent runs
  `WHEN_IDLE`, confirmations `INTERRUPT`, background bookkeeping `SILENT`.

## Milestones

1. **Spike**: raw voice loop on the GrapheneOS phone: key in settings, connect `gemini-4-live`,
   mic → model → speaker, barge-in, transcription. Answers the VERIFY items (kotlin-genai on
   Android, thinking level change, voices API previews).
2. **Assistant shell**: VoiceInteractionService, sheet UI with presence shape + captions,
   state machine, silence timeout, foreground service, lock-screen limits.
3. **Search**: Exa tools, source cards, cost tracking.
4. **History & memory**: Room, history screen (adaptive), memory tools, export/import.
5. **Vision**: camera, one-shot screen, continuous screen share, Proactive Video toggle.
6. **Device actions**: timers/alarms/reminders, apps/links/maps, calls/SMS/share, media/device.
7. **Accessibility agent**: phone control with the confirmation gate and global stop.
8. **MCP client**: server config, allowlists, dynamic tools.
9. **Onboarding, settings polish, debug panel, release CI** (GMS-free check, signed tag builds).
10. **T3 Code**: native client, pairing, thread tools (built right after milestone 3 polish).

## Open items
- None. Remaining unknowns are the VERIFY items, answered by milestone 1 (spike).
