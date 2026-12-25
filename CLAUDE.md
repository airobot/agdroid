# agdroid project notes

agdroid is an unofficial Android client for agterm: Kotlin, Jetpack Compose, ssh through ConnectBot sshlib, and a
trimmed Termux terminal view. It talks to the Mac only over what agterm already offers its iPhone app.
`README.md` is the product synopsis; `docs/protocol/` holds the protocol notes traced from agterm's sources.

## Working norms

- The phone follows agterm's iPhone app: order, labels, icons, colors, status marks and behavior. A difference needs
  a reason that comes from Android or from data the phone is not sent. Before building a feature, read how the iPhone
  app does it in agterm's `ios/` and `agtermCore/` and name the source file you follow.
- Never invent protocol. Announce a capability in `Presentation.PHONE_KINDS` only when the phone fully handles it;
  an announced kind the phone cannot decode makes the Mac end the presentation.
- Every UI behavior is consistent and unsurprising: a key or gesture acts on what the user sees, never on a layer
  hidden behind it (typing must not reach the terminal under a page).
- A control that exists elsewhere in the app looks and behaves the same in the new place: reuse its component.
- Where it sits and how it looks follow Material 3, not iOS: the iPhone app decides what a screen offers, Material 3
  decides the Android form. A basic dialog closes with a text "Cancel" action to the left of the confirming ones, never
  a close icon; an X at the top is only for full-screen dialogs and pages. Check a new control against the Material 3
  component guidelines before calling it done.
- A new setting goes into the Settings section it belongs to (Notifications, Theme, Language, Security, Screen, Terminal,
  Text for the terminal, Updates, About); only a group of two or more settings that fits none gets a new section.
- Strings a user reads exist in English (`values`) and Russian (`values-ru`).
- Security boundaries are code, not comments: the phone key stays in Android Keystore, the Mac host key is pinned,
  page WebViews load nothing outside what the page was opened with, and pages never receive files.
- Comments and docs are kept short: only non-obvious constraints, rejected alternatives, or why the obvious code fails.
  Never narrate code or keep change history in comments; that belongs in the commit message.
- Code a user sees on a real device is checked on a device or emulator before it is called done; say what was checked.

## Toolchain and gates

- minSdk stays 29 (Android 10, about 94% of devices in late 2026). Raise it only when a feature needs a system API
  that the minimum lacks and a fallback would cost more than the devices lost: name the API and the share lost, and ask first.
- Android SDK platform 37, Java 21 for the JVM tests (Robolectric). If Gradle does not find Java 21, set
  `org.gradle.java.installations.paths` in `~/.gradle/gradle.properties`, never in the repository.
- The gate for every code change: `./gradlew :app:testDebugUnitTest`, run once at the end, never narrowed to what changed.
  `scripts/install-hooks.sh` makes it a pre-commit check; CI runs the same tests and `assembleDebug`.
- `scripts/e2e.sh` and `app/src/androidTest/.../e2e` need a device and a real Mac running agterm. They are not in the gate or CI;
  run the ones covering the change when it touches connection, terminal or page behavior, and only after asking.
  On an emulator set `AGDROID_E2E_PIN` to its screen-lock PIN: the script unlocks the screen and answers the app lock with it.
- `app/src/androidTest/.../device` checks what only a device has (Keystore, WebView profiles, the page bridge's script policy) without a Mac: a device or
  emulator with a screen lock, unlocked within 5 minutes. Run it with `am instrument -e package dev.agdroid.device`
  when `ssh/DeviceKey.kt`, `ui/PageProfiles.kt`, `core/PageBridge.kt` or `injectTheme` changes. Never through `connectedAndroidTest` on a paired device:
  Gradle uninstalls the app afterwards and the pairing goes with it.
- A change a user would notice gets a line under `## [Unreleased]` in `CHANGELOG.md` and the same line in Russian in
  `CHANGELOG.ru.md`, written for users: the release carries both, the app shows the one in its language.
- Releases: in both changelogs rename `[Unreleased]` to `[X.Y.Z] - date` and open a new empty one, bump `versionCode` and `versionName` in
  `app/build.gradle.kts`, commit, then push the tag `vX.Y.Z`. `.github/workflows/release.yml` checks the tag against
  versionName, runs the tests, builds the signed APK and publishes the GitHub release with that CHANGELOG section as
  its notes (the app shows them on its update screen). The app offers releases to users (`core/Updates.kt`),
  so a tag is a release to everyone. `scripts/release.sh` builds the same APK locally into `dist/`.
  Before tagging, go through every line of the release's changelog section and name the test that fails if it breaks:
  a UI test for what the user does on a screen, a FakeMac test for what goes to and from the Mac, a `core/` test for a
  rule. A line with none gets its test in the same release, or a reason none fits (only looks, the system does it, needs
  a real device); say the result when proposing the release. A Fixed line has no such reason: it follows the fix rule
  under Tests.
  R8 shrinks but does not rename; anything found by reflection needs a keep rule in `app/proguard-rules.pro`,
  and a release build is checked on a device (`assembleRelease -Pr8check` installs over a debug build).
- A change to a screen the README shows (sessions, question card, settings, terminal, pages) retakes its shots in the
  same commit: `AGDROID_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests dev.agdroid.ui.ReadmeShots --rerun`, then
  look at what changed. Before each release, retake them all and add fictional data to `ReadmeShots` for what is new.

## Following agterm

agterm moves fast and its phone protocol is not a public API: until agterm 1.0 anything can change, and the iPhone app
gains features first. Before every push:

- Compare the latest agterm release (`gh release view -R umputun/agterm`) with the version in
  `docs/protocol/README.md`. A newer one: upgrade the Mac, rerun `scripts/e2e.sh` (after asking) and check the hello's
  negotiated `kinds` still match `Presentation.PHONE_KINDS`.
- In a local clone of umputun/agterm, `git fetch` and read `git log <checked>..origin/master -- ios agtermCore` since
  the commit in `docs/protocol/README.md`: new iPhone features and changed frames become work here.
- Update the checked release and commit in `docs/protocol/README.md` in the same push.
- An audit of the iPhone app against agdroid (feature by feature, as `plans/ios-parity.md`) reads agterm's
  `origin/master`: `git fetch`, then check out or fast-forward master in the clone, never a stale or PR branch.
  What master no longer has is not work here.

## Tests

Slow and worthless tests are a cost. Test what a user would suffer from and nothing else would show.

- Add a test only when you can name that failure: lost or replayed input, a crossed security boundary, a break with
  an agterm version, a race or hang, input reaching the wrong layer, or a shipped bug with a non-obvious cause.
  Adding no test is a normal answer.
- A fix for a bug a user saw comes with a test that fails without the fix: revert the fix once and watch it fail.
  "Cannot reproduce it in a test" counts only after trying; say in the commit message what was tried.
- Never test wording, labels, defaults, layout numbers, that a call reached a mock, or encode then decode by the same code.
- Prefer the cheapest layer: `core/` unit tests, then the fake ssh Mac (`FakeMac`, Apache MINA) for protocol flows,
  then Robolectric for a Compose behavior. No fixed sleeps; every wait is bounded.
- The whole JVM suite stays around a minute. A change that slows it speeds up or cuts tests before it ships.
- A test that fails once and passes alone is a flake: find the cause before calling it one.
- `scripts/coverage-map.sh` runs the JVM tests with JaCoCo and writes `app/build/coverage-map/index.html`: each screen's
  shot tinted by its line coverage, files as a heat map, and screens by test level. A new screen gets an entry in
  `scripts/coverage_map.py`.

## Module boundaries

- `core/` is plain Kotlin: protocol frames, parsing and state, no Android views. Put logic here when it can live here.
- `ssh/` owns connections, channels and streams; `hosts/` pairing and keys; `ui/` Compose screens and WebViews;
  `service/` the background watcher and notifications.
- `terminal/` is Termux code under Apache 2.0. Change it only where agdroid needs to, and mark every modified or added
  file in its header and in `terminal/README.md`.
- Third-party code keeps its license: a new bundled asset or library also goes into `NOTICE` and the in-app license list
  (`ui/About.kt`).

## Private data

Never commit personal data: real host names, tailnet names, IP addresses, key fingerprints, user names, home paths,
or real session and workspace names. Test fixtures use synthetic values (`mac.example.ts.net`, `/Users/me`).
