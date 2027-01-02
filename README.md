# agdroid

[![build](https://github.com/airobot/agdroid/actions/workflows/ci.yml/badge.svg)](https://github.com/airobot/agdroid/actions/workflows/ci.yml)

An unofficial Android client for [agterm](https://github.com/umputun/agterm), the macOS terminal for coding agents.
It does on Android what agterm's iPhone app does: follow your sessions, see which agent needs you, answer it, and take
over a pane from the phone.

> **Unofficial.** agdroid is not affiliated with agterm or its author. It talks to agterm only over the paths agterm
> already offers its own phone app.

<p>
  <img src="docs/readme/sessions.png" width="24%" alt="Sessions with a Needs you section, dark theme">
  <img src="docs/readme/question.png" width="24%" alt="Answering a Claude Code question from the phone">
  <img src="docs/readme/sessions-light.png" width="24%" alt="Sessions, light theme">
  <img src="docs/readme/settings-light.png" width="24%" alt="Settings: theme, language, security">
</p>
<p>
  <img src="docs/readme/terminal.png" width="100%" alt="A Claude Code session on a tablet">
</p>
<p>
  <img src="docs/readme/review.png" width="32%" alt="Reviewing an agent's diff on a tablet: notes and a question">
  <img src="docs/readme/md.png" width="32%" alt="A markdown page on a tablet">
  <img src="docs/readme/files.png" width="32%" alt="Files of the project on a tablet, with git marks and Diff">
</p>

## How it works

No relay and no extra listener on the Mac. The phone connects to the Mac's ssh (macOS Remote Login, agterm in
*Live sessions* mode) or to an agterm-server host, with a key agterm registers when you pair.

Download the APK from [Releases](https://github.com/airobot/agdroid/releases).

- **Pairing**: the agterm pairing code (Settings ▸ Phones ▸ Add Phone), scanned or pasted. The scanner is CameraX and ZXing,
  so it works without Google Play services; the camera is used for nothing else. The phone's key is made in
  Android Keystore (StrongBox when the phone has it) and never leaves it; the Mac's host key is pinned from the code.
- **Sessions**: the live catalog (`catalog subscribe`), grouped by workspace, with agent status and a *Needs you*
  section at the top.
- **Terminal**: a live pane through `zmx attach`. The phone takes the grid while it is open and hands it back when it
  leaves. A key row has Esc, Tab, Ctrl, arrows and paste, which also copies an image to the host and types its path; pinch to zoom.
- **Questions**: Claude Code questions and agterm asks and picks, answered from the phone.
- **Pages** from agterm's presentation stream: markdown (with links between `.md` files), HTML, images, PDF, text and
  log files (search, wrap, follow), diffs (step through changes and files), JSON Lines (expand records), and dev servers
  on the Mac's localhost, forwarded over ssh.
- **Files** (agterm 0.51.0): browse the folder a pane works in from the terminal menu, or one opened on the Mac; filter,
  git marks, and what changed in each file. On a tablet the list stays next to the file.
- **Reviews** (agterm 0.50.0): an agent asks you to read a document, a git diff or a rendered HTML page; write notes on its
  lines, answer its questions and submit. What you type is saved on the Mac and follows you between devices.
- **Notifications**: a background service watches the catalog and tells you when a session is blocked or finished.
  agterm's push relay needs App Attest, which only iOS has, so there are no server pushes.
- **Updates**: once a day, or when you tap Check now in Settings, the app asks GitHub for the latest release and shows
  what's new in its language. Update downloads the release APK, checks it against the release's SHA-256 file and hands
  it to Android, which asks you to confirm and installs it only if it carries the same signature. Daily checks can be
  turned off in Settings.
- **Pictures** Claude Code shows in the terminal: tap one to see it full screen. Claude Code sends the terminal only a
  small preview; to get the original, see below.
- Light, dark and black themes; English and Russian.

### Original pictures

Claude Code does not print where a picture it read came from. This hook in `~/.claude/settings.json` on the Mac prints
`🖼 <path>` under each picture it reads with Read; tapping such a picture on the phone then asks agterm to show the file
as an image page (`agtermctl session overlay open --image`), and the original comes over the same ssh. Pictures pasted
into Claude have no path and open as the preview.

```json
{ "hooks": { "PostToolUse": [ { "matcher": "Read", "hooks": [ { "type": "command",
  "command": "f=$(jq -r '.tool_input.file_path // empty'); case \"$f\" in *.[pP][nN][gG]|*.[jJ][pP][gG]|*.[jJ][pP][eE][gG]|*.[gG][iI][fF]|*.[wW][eE][bB][pP]) jq -cn --arg p \"$f\" '{systemMessage: (\"🖼 \" + $p)}';; esac" } ] } ] } }
```

## Requirements

- agterm 0.47.2 or newer on the Mac, with Live sessions on, or an agterm-server host.
- The phone must reach the Mac's ssh: the same network, or a VPN such as Tailscale.
- Android 10 (API 29) or newer.

## Build

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # JVM tests
scripts/install-hooks.sh            # run the JVM tests before every commit
```

Rules for contributors and coding agents: [CONTRIBUTING.md](CONTRIBUTING.md) and [CLAUDE.md](CLAUDE.md) (`AGENTS.md` points to it).

The JVM tests need Java 21 (Robolectric). If Gradle does not find one, set `org.gradle.java.installations.paths` in
`~/.gradle/gradle.properties`, for example to the JBR inside Android Studio.

## Tests

- Unit tests for the protocol parsers and state (catalog, presentation, pages, pairing code, diff and JSON Lines).
- Integration tests against a fake Mac: a real ssh server (Apache MINA SSHD) that speaks agterm's catalog and
  presentation streams.
- UI tests with Robolectric and Compose.
- End-to-end tests (`scripts/e2e.sh`, `app/src/androidTest`) that drive the app on a phone or emulator against a real
  Mac running agterm.

## Layout

- `app/` — the app: `core/` protocol and state, `ssh/` connections and streams, `hosts/` pairing and keys,
  `ui/` Compose screens.
- `terminal/` — Termux's terminal emulator and view, modified (see `terminal/README.md`).
- `docs/protocol/` — notes on agterm's phone protocol, traced from agterm's sources (in Russian).

## License

MIT, see [LICENSE](LICENSE). Third-party code and its licenses are listed in [NOTICE](NOTICE) and in the app under
Settings ▸ About ▸ Open-source licenses.
