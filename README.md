# Purple

A voice assistant for Android 14+ built on Gemini Live, made for GrapheneOS and free of Google Play
services. Bring your own API keys: there is no backend, and the phone talks to the APIs directly.

[<img src=".github/assets/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.first_uninteresting_username.purple%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ffirst-uninteresting-username%2Fpurple%22%2C%22author%22%3A%22first-uninteresting-username%22%2C%22name%22%3A%22Purple%22%7D)

## What it does

- **Talk or type.** A live voice conversation, with captions and a text mode on the same session.
  Continue old conversations from History.
- **Search the web** with Exa (optional key), with sources shown in the sheet.
- **Act on the phone:** timers and alarms, open apps and links, calls and messages, notifications
  and media control, and full phone control by sight through the accessibility service (tap,
  type, scroll), with confirmation before anything risky.
- **See:** camera and screen sharing.
- **Tools:** weather (Open-Meteo), location, clipboard, JavaScript for maths and conversions,
  memory across conversations.
- **Delegate:** an optional sub-agent on any OpenAI- or Anthropic-compatible endpoint takes long
  tasks off the live conversation.
- **Connect:** your own MCP servers, and a native client for a T3 Code server.
- **Entry points:** default assistant (long-press power or the assistant gesture), launcher, Quick
  Settings tile, share sheet.
- **Cost tracking** per conversation, from the token counts Gemini reports.

## Install

1. Add this repository in [Obtainium](https://github.com/ImranR98/Obtainium) (badge above), or
   download `purple-X.Y.Z.apk` from [Releases](https://github.com/first-uninteresting-username/purple/releases)
   and check it against the `.sha256` file.
2. Open Purple and allow the microphone and notifications.
3. **Settings → Keys:** paste a Gemini API key from AI Studio (billing-enabled project). "Key works"
   confirms it and loads the Live models and voices. Add an Exa key for web search if you want it.
4. Make Purple the default assistant: **Choose default assistant** → Digital assistant app → Purple.
   On GrapheneOS, long-press power or turn on the assistant gesture in Settings → System → Gestures.

Keys are stored encrypted with Android Keystore. A lost phone means rotating the keys; set a
budget alert on the Google Cloud project.

## Build and test

Needs JDK 17+ and the Android SDK (compileSdk 37.1).

```bash
./gradlew assembleDebug                         # build
./gradlew test                                  # unit tests (JVM + Android local tests)
./gradlew :app:lintDebug                        # lint, library modules included
tools/ci/check-no-gms.sh                        # fail on Play services / Firebase in any dependency graph
./gradlew :feature:sheet:verifyRoborazziDebug   # screenshot tests against committed baselines
```

`:core:live`, `:core:tools` and `:core:t3` are plain Kotlin/JVM and test without the Android tooling.
Screenshot baselines are recorded on CI (x86): run the **CI** workflow by hand with
`record_screenshots=true` and commit what it produces.

Every pull request's CI run uploads a debug APK (artifact **purple-debug-apk**). Debug builds use
a different key from releases, so switching between them needs an uninstall, which deletes the
saved keys.

## Releases

Push a tag `vX.Y.Z`. The **Release** workflow checks for Play services, runs the tests, builds the
signed APK (version name from the tag) and publishes a GitHub release with generated notes.
Running the workflow by hand builds an unsigned dry run instead.

The release keystore and its passwords are in `secrets/release.yaml`, encrypted with sops to the
maintainer's age key (`run0 sops-easy -d secrets/release.yaml`). The workflow reads the same values
from the repository secrets `PURPLE_KEYSTORE_BASE64`, `PURPLE_KEYSTORE_PASSWORD`, `PURPLE_KEY_ALIAS`
and `PURPLE_KEY_PASSWORD`. Never commit the decrypted keystore.

## Layout

| Module | What |
|---|---|
| `:app` | Entry points (assistant service, launcher, QS tile, share target), wiring |
| `:core:live` | Session state machine, `LiveSession` and the Gemini Live client |
| `:core:tools` | Tool registry, dispatcher, confirmation gate, and every tool |
| `:core:t3` | T3 Code client: pairing, REST, `/ws` RPC, thread notices |
| `:core:audio` | Mic capture, playback, routing, audio focus |
| `:core:vision` | Camera and screen frames |
| `:core:data` | Room history, settings, encrypted key store, cost tracking |
| `:feature:sheet` | The assistant sheet |
| `:feature:history`, `:feature:settings`, `:feature:onboarding` | Screens |
| `:a11yservice` | Accessibility service, separate so it is easy to audit |

Docs:

- [PLAN.md](PLAN.md): the spec, with every design decision and its reason
- [docs/verify.md](docs/verify.md): Gemini Live and Exa API behaviour, measured with the scripts in `tools/verify/`
- [docs/t3code.md](docs/t3code.md): the T3 Code protocol as Purple uses it

No Google Play services or Firebase dependencies, ever: CI enforces it.
