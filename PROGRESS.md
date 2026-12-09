# Overnight progress

Handoff file for sequential agent runs (see PLAN.md for the spec). Newest notes at the bottom of
each section.

## Tasks (in order)
- [ ] N1 Scaffold: Gradle Kotlin DSL + version catalog, modules from PLAN.md "Architecture"
      (`:app`, `:core:live`, `:core:audio`, `:core:vision`, `:core:tools`, `:core:data`,
      `:feature:sheet`, `:feature:history`, `:feature:settings`, `:feature:onboarding`,
      `:a11yservice`), applicationId/namespace `io.github.first_uninteresting_username.purple`,
      minSdk 34, Compose + Material3 1.5.0, GitHub Actions CI (build, unit tests, lint) with a step
      that fails if any `com.google.android.gms` / `com.google.firebase` artifact is in any
      dependency graph. Short README pointing to PLAN.md.
- [ ] N2 VERIFY via the real APIs (scripts under `tools/verify/`, results in `docs/verify.md`,
      keys from ~/purple-night/keys, never printed):
      (a) can `gemini-4-live` combine Google Search grounding with function tools in one session;
      (b) can `thinking_level` change mid-session (send_context_update or otherwise) or does it
      need a reconnect with a resumption handle;
      (c) does `GET /v1beta/voices` return preview/sample audio;
      (d) does `googleapis/kotlin-genai` Live connect/stream/tool-call work on the JVM (with
      `gemini-4-live`), and what it lacks vs the raw protocol;
      (e) Exa: `lite` search latency, `/contents`, Agent `effort: minimal` latency and returned
      cost fields.
- [ ] N3 `:core:live` session state machine (PLAN.md "Session state machine") + exhaustive unit tests.
- [ ] N4 `:core:tools`: registry (schema, BLOCKING/NON_BLOCKING, side-effect class, lock-screen
      allowed, enabled), dispatcher, confirmation gate (per-session override, model-requested
      confirm), lock-state tool filtering + tests.
- [ ] N5 Exa client + tools quick_search / search / read_url / research (Agent minimal), with
      MockWebServer tests and per-call cost accounting.
- [ ] N6 `:core:data`: Room schema (conversations, turns, sources, tool calls, usage/cost,
      memories), DataStore settings, Keystore-backed key store, retention cleanup, cost tracker
      (Gemini usageMetadata × price table, Exa per call) + tests.
- [ ] N7 `:core:live` LiveSession interface + kotlin-genai implementation (or raw WebSocket if N2
      says so), setup builder, capability profiles, resumption/GoAway handling, tested against a
      fake Live WebSocket server.
- [ ] N8 `:feature:sheet` UI: presence shape composable (MaterialShapes + Morph, Soft & calm
      mapping, expressive springs, subtle amplitude reaction, reduced-motion cross-fade), captions,
      source cards, FloatingToolbar, confirm chip; Roborazzi screenshot tests per state.

## Decisions made overnight

## Questions for the user

## Run log
