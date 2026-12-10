# Purple

Android voice assistant (Gemini Live + Exa search) for GrapheneOS and other Android 14+ devices.
Bring your own Gemini and Exa API keys; there is no backend.

[<img src=".github/assets/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.first_uninteresting_username.purple%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ffirst-uninteresting-username%2Fpurple%22%2C%22author%22%3A%22first-uninteresting-username%22%2C%22name%22%3A%22Purple%22%7D)

Or add this repository's URL in [Obtainium](https://github.com/ImranR98/Obtainium), or download the APK from Releases.

- Spec and decisions: [PLAN.md](PLAN.md)
- Overnight build handoff: [PROGRESS.md](PROGRESS.md)
- API verification results: [docs/verify.md](docs/verify.md)

## How to try it on the phone

1. Download the latest debug APK: open the newest **CI** run for the pull request (Actions tab),
   artifact **purple-debug-apk** (a zip with `app-debug.apk`). Or with the GitHub CLI:
   `gh run download --repo first-uninteresting-username/purple -n purple-debug-apk`.
2. Install: `adb install -r app-debug.apk` (or open the APK on the phone and allow the install).
   Every CI debug build is signed with the same public debug key, so later builds update in place.
3. Open **Purple** → **Allow microphone and notifications**.
4. **Settings: keys, model, voice** → paste your Gemini API key (AI Studio, billing-enabled
   project) and save; "Key works" confirms it and loads the Live models and voices. Optionally add
   an Exa key for web search.
5. Back on the home screen tap **Talk**, or make Purple the default assistant (**Choose default
   assistant** → Digital assistant app → Purple) and use the assistant gesture / long-press power.
   GrapheneOS: enable the assistant gesture under Settings > System > Gestures.
6. While a session runs, the notification has Mute and End; the session ends after 10 s of silence.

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

## Releases (tag → signed APK → GitHub release, for Obtainium)

1. The release keystore and its passwords are in `secrets/release.yaml`, encrypted with sops to the
   age key of the maintainer's machine (`.sops.yaml`). Decrypt it with
   `run0 sops-easy -d secrets/release.yaml`. Never commit the decrypted keystore.
2. The **Release** workflow reads the same values from the repository secrets
   `PURPLE_KEYSTORE_BASE64`, `PURPLE_KEYSTORE_PASSWORD`, `PURPLE_KEY_ALIAS` and `PURPLE_KEY_PASSWORD`
   (already set; to restore them, decrypt the sops file and `gh secret set` each value).
3. Tag and push: `git tag vX.Y.Z && git push origin vX.Y.Z`. The **Release** workflow checks for
   Play services, runs the tests, builds the signed release APK (`purple-X.Y.Z.apk` + `.sha256`) and
   creates the GitHub release with generated notes.
4. Obtainium: add `https://github.com/first-uninteresting-username/purple`.

Running the Release workflow by hand builds an unsigned release APK as a dry run (artifact
`purple-release-dryrun`); no release is created. The release key differs from the public debug
key, so switching from a CI debug build to a release build needs an uninstall first.

## Modules

| Module | What |
|---|---|
| `:app` | Entry points (assistant service, launcher, QS tile, share target), wiring |
| `:core:live` | Session state machine, `LiveSession` interface + Gemini Live client (JVM) |
| `:core:tools` | Tool registry, dispatcher, confirmation gate; Exa, T3, memory, device, phone, screen, agent and MCP tools (JVM) |
| `:core:t3` | T3 Code client: pairing, REST, `/ws` RPC, live shell with notices (JVM) |
| `:core:audio` | Mic capture, playback with flushable buffer, routing, focus |
| `:core:vision` | Camera and screen frames |
| `:core:data` | Room history, settings, encrypted key store, cost tracking |
| `:feature:sheet` | Assistant sheet UI (presence shape, captions, sources, toolbar) |
| `:feature:history`, `:feature:settings`, `:feature:onboarding` | Screens |
| `:a11yservice` | Accessibility service (separate for easy audit) |

No Google Play services or Firebase dependencies, ever: CI enforces it.
