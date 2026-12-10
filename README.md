# Purple

Android voice assistant (Gemini Live + Exa search) for GrapheneOS and other Android 14+ devices.
Bring your own Gemini and Exa API keys; there is no backend.

- Spec and decisions: [PLAN.md](PLAN.md)
- Overnight build handoff: [PROGRESS.md](PROGRESS.md)
- API verification results: [docs/verify.md](docs/verify.md)

## Build and test

Requires JDK 17+ and the Android SDK (compileSdk 37.1).

```bash
./gradlew assembleDebug      # build
./gradlew test               # all unit tests (JVM + Android local tests)
./gradlew :app:lintDebug     # lint (includes library modules)
tools/ci/check-no-gms.sh     # fail if Play services / Firebase appear in any dependency graph
./gradlew :feature:sheet:verifyRoborazziDebug   # screenshot tests vs. committed baselines (x86 CI)
```

API verification scripts (need your own keys in `~/purple-night/keys/{gemini,exa}.key`):
`tools/verify/run.sh <script>.py`; results are summarised in [docs/verify.md](docs/verify.md).

The pure-Kotlin modules (`:core:live`, `:core:tools`) build and test without the Android SDK
tooling: `./gradlew :core:live:test :core:tools:test`.

## Modules

| Module | What |
|---|---|
| `:app` | Entry points (assistant service, launcher, QS tile, share target), wiring |
| `:core:live` | Session state machine, `LiveSession` interface + Gemini Live client (JVM) |
| `:core:tools` | Tool registry, dispatcher, confirmation gate, Exa client + tools (JVM) |
| `:core:audio` | Mic capture, playback with flushable buffer, routing, focus |
| `:core:vision` | Camera and screen frames |
| `:core:data` | Room history, settings, encrypted key store, cost tracking |
| `:feature:sheet` | Assistant sheet UI (presence shape, captions, sources, toolbar) |
| `:feature:history`, `:feature:settings`, `:feature:onboarding` | Screens |
| `:a11yservice` | Accessibility service (separate for easy audit) |

No Google Play services or Firebase dependencies, ever: CI enforces it.
