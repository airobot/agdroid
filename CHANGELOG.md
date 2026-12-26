# Changelog

Every release has a section here; its text becomes the GitHub release notes and the app's update screen.
Write for people who use the app: what they can do now, what works better, what was fixed.
Every line also goes into CHANGELOG.ru.md: the release carries both, and the app shows the one in its language.

## [Unreleased]

### Changed

- WebView pages (HTML, URL, markdown and images) now support pinch-to-zoom and honor their own background color while letting an authored `body` background fill the screen (as on the iPhone).
- A standalone page session whose page calls `window.close()` now closes on the phone, and JavaScript alert, confirm and prompt popups are suppressed (as on the iPhone).

### Fixed

- Non-browsing URL pages now stay on their initial scheme and port, script-triggered navigations no longer pop up "Open in browser?", and cancelling an external-link prompt silences repeat prompts until you touch the page again (as on the iPhone).
- File-input and sidebar-panel text guards now apply across frames on JavaScript-enabled pages when WebView supports document-start scripts (falling back to main-frame HTML injection on local file pages and native file-chooser/drag refusal when scripts are off), and JavaScript-enabled URL pages receive the app's theme variables in the main frame when document-start scripts are supported, without enabling JavaScript on pages opened without scripts (as on the iPhone).

## [0.13.0] - 2026-12-25

### Changed

- A long press in a terminal selects the word without the brackets, quotes and punctuation around it, or the whole link, so Open link is there right away. Keep holding and drag to add whole words (as on the iPhone).

### Fixed

- A message panel over the terminal whose heading holds a very long run of spaces no longer freezes the app, and a heading that ends in `#`, as in "C#", keeps it.
- When the Mac does not give the phone a window, the session list says why; it used to say there were no sessions. New session shows the same reason, or that the Mac has no open windows, and no longer loads forever (as on the iPhone).
- The first text selection in a terminal has its handles right away; they appeared only from the second one.

## [0.12.0] - 2026-12-25

### Changed

- The terminal keeps a narrow margin at both sides, so text no longer touches the screen edge, and a pink workspace is now easy to tell from a red one (as on the iPhone).
- The panels from a Mac's sidebar are now hidden below the session list; turn them on in Settings → Screen → Sidebar panels. While they are off, nothing of them is loaded from the Mac (as on the iPhone).

### Fixed

- A program that prints its whole conversation again when the terminal changes size, such as agy, no longer scrolls it past when you open a session, switch split panes or open the keyboard: the text stays still until the printing stops, 2 seconds at most. A key or a touch shows the live screen at once (as on the iPhone).
- The progress line of an opening session no longer changes the terminal's size, which made such programs print once more.
- A tap on a session that has ended or has no terminal now says why it did not open; it used to do nothing. A notification for a session that is no longer in the list says so too (as on the iPhone).
- When pairing reaches a server whose key the code does not list, the phone says another ssh server may have answered and what to check.
- A host added by its IP address is named by the whole address, not by its first number. An empty name in "Rename host" restores the automatic one.

## [0.11.0] - 2026-12-24

### Changed

- The system Back over a page goes back in the page's own history first and leaves the page only when there is none, with the matching predictive back preview; a sidebar panel's page never takes Back from the list (as on the iPhone).

### Fixed

- Background notifications follow the Macs you pair, forget or rename right away: a newly paired Mac was silent and a forgotten one kept notifying until the app restarted.
- A page's own reload request without `current` reloads the file or address the page was opened with, as on the Mac and the iPhone, not the page shown now.

## [0.10.0] - 2026-12-24

### Added

- Settings → Screen: "Only flagged in Needs you". While the list shows flagged sessions, Needs you keeps only flagged ones too, and the filter says how many it hides (as on the iPhone).
- The session list shows the line a session sets with `agtermctl session info`, with its markdown and colors, under its context line (as on the iPhone; needs an agterm newer than 0.48.0).
- Buttons and forms on HTML pages a session shows (`data-agterm`, and `agterm.request` on a page with scripts) now work on the phone: they act on the Mac as on the iPhone. A page shown without scripts still runs none of its own.
- Mac windows' sidebar panels show docked under the session list, one tab per window, folded until you open them; the header menu reloads or closes a panel on the Mac (as on the iPhone; needs an agterm newer than 0.48.0).

## [0.9.0] - 2026-12-23

### Added
- Selecting a link in the terminal offers Open link and Copy link, as in the iPhone app.
- Settings ▸ Terminal ▸ Hide split switch gives a split's Left / Right row to the terminal: swipe sideways to switch halves, and the shown half is named under the session's name.

### Changed
- A CSV or TSV page from the Mac can line its columns up, with the first row bold and kept in view while scrolling (the Columns button); with an agterm that opens such pages in columns, the phone does too.
- With one host paired, the app opens on its sessions; the back arrow leads to the host list.
- A link from the terminal asks before it opens and shows its whole address, since a program can put any address behind its text.
- A link to a server on the Mac itself (localhost, 127.0.0.1) opens as a page over the session, through the phone's ssh connection, instead of in the phone's browser, which looked for it on the phone.

### Fixed
- The terminal's selection menu no longer has a More item that did nothing.
- When Claude Code shows several pictures in a row, tapping one opens its own original instead of the first one's.
- A message sent from Text no longer comes back as a draft when the keyboard was still finishing its last word (seen with Yandex Keyboard).
- Links in a list without spaces after its commas open each on its own; a link shortened with "…", one running off the bottom row or one with a port no server can have is no longer offered, since it would open another page.
- A long host name under the session's name no longer pushes the agent's status off the line: the name is shortened in its middle.
- Snoozing or waking a session on a Mac whose agterm is too old to snooze now says to update agterm instead of showing a raw error.

## [0.8.0] - 2026-12-22

### Added
- With a Claude Code hook on the Mac that prints a picture's path under it (README, "Original pictures"), tapping the picture opens the original from the Mac in full quality instead of the preview.
- Scrolling down a web page hides the bars around it, the terminal's included, so the page gets the whole screen; scrolling up or reaching the top brings them back. On a picture a tap hides and shows them, and in the full-screen view of a terminal picture a tap hides the close button.
- Text you type in the Text panel is kept for its pane until it is sent: leaving the session, switching halves of a split or a page over the terminal no longer loses it, and a dot on the Text key shows a draft is waiting. Cancel with text asks whether to delete or keep it. A draft for a half of a split that ended can be copied. Drafts stay in memory only.
- Flag or unflag a session from its long-press menu, as on the Mac.
- A session's long-press menu has icons on its items, as in the iPhone app, and opens where you pressed instead of at the screen edge.

### Changed
- The welcome screen of a fresh install sits in the middle of the screen instead of at the top, and its Continue button no longer stretches across a wide screen.
- A picture opened full screen from the terminal shows sharp at a whole multiple of its size instead of stretched and blurry; pinch or double-tap to zoom. Claude Code sends the terminal a small preview, not the original.

### Fixed
- A tap on a link in Claude Code opened it twice; it opens once now.

## [0.7.0] - 2026-12-21

### Added
- In a split session, swipe sideways on the terminal to switch to the other pane: left for the right or bottom pane, right for the left or top one. On a pane kept at the host's size, keep dragging past its edge.

### Changed
- Face unlock opens the app and connects without an extra "Confirm" tap.

## [0.6.0] - 2026-12-21

**Connecting now asks for your fingerprint or PIN** if you have not confirmed in agdroid for 5 minutes, even right after unlocking the phone, as on the iPhone. This is expected, not a bug.

### Added
- Settings ▸ About ▸ Changelog shows what each version brought, in the app's language, without going online.
- Settings ▸ Security ▸ Lock with fingerprint: the app asks for your fingerprint or PIN when it opens and after a minute away, and recent apps do not show its screen. The iPhone app has no such lock.
- On first launch the app offers to turn on alerts and the fingerprint lock; it asks for the camera only when you scan a pairing code.

### Changed
- Settings are grouped by what they change: Language sits next to Theme, and update checks have their own Updates section before About. Coming back from a page in Settings keeps your place in the list.
- Connecting to a host asks for your fingerprint or PIN when you have not confirmed in agdroid for 5 minutes, as on the iPhone: unlocking the phone no longer counts, so whoever picks up your just-unlocked phone cannot open your sessions. Background alerts keep working as before.

## [0.5.0] - 2026-12-21

**Pair your hosts again after updating.** The phone now has a new key that asks for your fingerprint or PIN, as on the iPhone. Hosts paired before say "Pair again" and keep working with the old key until you do: add the host again in the app, then remove the old entry for this phone in agterm on the Mac (Settings ▸ Phones). The phone needs a screen lock.

### Added
- The phone's key now works only within 5 minutes of a fingerprint, PIN or screen unlock, as on the iPhone: past that, connecting asks for your fingerprint or PIN first. It needs a screen lock. Hosts paired before are marked "Pair again": they keep connecting with the old key until you pair them again, keeping the name you gave the host (then remove the old phone entry in agterm on the Mac).
- Keep current size setting: a pane opens at the size it has on the Mac instead of fitting the phone; pinch zooms, two fingers move around it. If the size cannot be read, the pane offers Retry or Open at phone size. As in the iPhone app. To open one session at the other size without changing the setting, touch and hold it in the list: Open at current size, or Open at phone size while the setting is on; the choice lasts until you go back to the list. Over a pane at the host size, a one-finger drag that sets off sideways moves it sideways. As in the iPhone app.
- Tables and frames drawn with box characters show solid lines, with no gaps between rows, as in the iPhone app.
- Pages opened with `--persistent` keep their sign-in and cookies in one shared store; any other page gets its own, cleared when it closes, as in the iPhone app.
- When the Mac shares its terminal theme with phones, a pane takes the Mac's colors, as in the iPhone app.
- A "needs you" notification goes away by itself once the session no longer waits: answered on the Mac, closed, or its window closed, as in the iPhone app.
- Adding a host lets you name this phone as the host will list it (no spaces or quotes); the name is kept for the next pairing, as in the iPhone app.
- If a host presents another key than the one paired, the app stops dialing it and shows both fingerprints with "Forget", as in the iPhone app; before, it kept retrying with a one-line error.
- With two pages hidden over a pane, the show-page button offers a menu of both, each marked by the place it fills, so the lower one is reachable too, as in the iPhone app.
- Settings: a "Smooth scrolling" switch (off, history scrolls a whole line at a time), and links to agterm's phone guide and discussions under About, as in the iPhone app.
- When a session ends while text is waiting in Compose, its card offers "Copy draft", as in the iPhone app.
- Page sessions get the same "⋮ → Custom commands" menu as the terminal, as in the iPhone app.
- In a Claude question card, the text Claude wrote before the question is folded to five lines with "more", so the choices stay in view, and shows bold, italic, code and struck-through text, as in the iPhone app. Links show their label only and do not open.
- With the "busy or changed in the last 5/15/60 minutes" filter on, each session shows when its status changed, as in the iPhone app.
- Status marks take the shape, color and blinking the Mac sets (`agtermctl session status --shape --color --blink`): star, bolt, bell, checkmark and the rest, as in the iPhone app.
- When the Mac has several windows, each window heading shows the most urgent status of its sessions and folds with a tap, as in the iPhone app. Folded windows and folders stay folded the next time you open the app.
- The host list shows each host's connection as in the iPhone app: connected, connecting, or not reachable with when it was last seen, plus its window count and the most urgent session status.
- Snooze, as in the iPhone app: long-press a session to snooze it (or its parent) for an hour up to a week and pick how it wakes. Snoozed sessions leave the list for a folded "Snoozed" section with their return time, stay out of "Needs you" and notifications, and opening one wakes it first.
- Answering from the phone now clears the session's "waiting" or "done" mark on the Mac, as the iPhone app does: opening the pane, typing, Enter and Ctrl+C tell the Mac, and its reset rule decides.
- The terminal's subtitle shows what the agent is doing (working, waiting, done, idle) while the pane is live, as in the iPhone app.
- The status panel a program puts over a session on the Mac (`agtermctl session hud`, for example the release board's) now shows over the terminal on the phone too, as in the iPhone app: in the same corner and colors, with its spinner, and gone when the Mac takes it down. Taps go through it to the terminal.
- Tap an image in the terminal to see it full screen: pinch to zoom, double-tap to zoom in or back, Back or the cross to return. The tap no longer opens the keyboard.

## [0.4.3] - 2026-12-20

### Added
- Swipe typing works in the terminal; the keyboard still does not autocorrect what you type there.
- Images that a program shows in the terminal, such as Claude Code's, now appear on the phone instead of empty cells. Only images shown while the session is open on the phone appear: the Mac does not resend earlier ones.

### Changed
- Text for the terminal opens as a panel over the terminal, in its colors, as in the iPhone app: the prompt stays in view while you type. Drag its handle to move it down to the keyboard; the app remembers where. Send now pastes the text and presses Enter a moment later; turn off "Send presses Enter" in Settings to get Insert instead. The system Back hides the panel and keeps what you typed.

## [0.4.2] - 2026-12-18

### Added
- Links in the terminal are underlined; tap one to open it in the phone's browser. A tap anywhere else still opens the keyboard.

## [0.4.1] - 2026-12-18

### Fixed
- Symbols such as the ✳ that Claude Code puts in session titles show as text, as on the Mac, instead of a colored emoji.
- The ⏺ that Claude Code puts before each reply shows as a plain dot instead of a squeezed emoji, and the ⏵⏵ of its mode line no longer shows as empty boxes.
- Names in Cyrillic or other non-Latin letters reach the Mac intact when renaming a session or naming a new workspace; they used to arrive as question marks.

## [0.4.0] - 2026-12-18

### Added
- New Session starts a session on the Mac in any workspace, or in a new workspace by name, and opens it, as in the iPhone app.
- Long-press a live session to rename it, duplicate it in the same folder, or start a companion for it. On an agterm new enough to check what closes along with it, the menu can also close it; the confirmation names its companions.
- Custom commands from the Mac's keymap run from the ⋮ menu of an open session.
- A host can be renamed from its ⋮ menu; the name lives only on this phone.
- Updates install from the app: Update on the banner or in What's new downloads the release, checks it against the release checksum and hands it to Android, which asks to confirm. Settings › Check now asks GitHub at once.
- What's new is shown in the app's language.

## [0.3.0] - 2026-12-18

### Added
- The session list can show only flagged sessions, as in the iPhone app; a flagged companion is listed on its own as `parent › companion`. Flagged sessions carry a small flag, and the filter you pick is remembered.
- Needs You names where each session sits, `window · workspace · parent › session`, so sessions with the same name tell apart, as in the iPhone app.
- Settings › Screen › Keep screen awake: the screen stays on while agdroid is in front, as in the iPhone app.
- Settings › Terminal › Text size: the same size a pinch sets, 8 to 20 pt with a reset to 11, as in the iPhone app.
- Scrolling through history follows the finger smoothly instead of jumping a row at a time, and a flick glides and settles on a whole row, as in the iPhone app.

### Fixed
- Terminal text stays readable in the light theme: colors programs picked for the Mac's dark background, such as Claude Code's lavender, yellow and gray, are darkened or lightened until they read, as in the iPhone app. Block shapes and hidden text keep their color.
- Typing in a pane pauses whenever the Mac stops confirming that the phone shows it, as in the iPhone app, so a key cannot reach an agent whose question waits in the list.

## [0.2.1] - 2026-12-18

### Added
- The "Text for the terminal" window has a Cancel button, as in the iPhone app. A tap outside it no longer drops text you typed.

### Fixed
- Images an agent shows in the terminal (Claude Code reading a picture) no longer turn into a block of odd symbols on the phone; their place stays blank, since the phone does not draw terminal images.

## [0.2.0] - 2026-12-18

### Added
- Split sessions: switch between the left and right (or top and bottom) pane above the terminal, as in the iPhone app.

### Changed
- The session list and the background watcher share one connection to each Mac instead of two.

## [0.1.0] - 2026-12-17

First public build.

### Added
- Pairing with agterm by QR code or pasted code; the phone's key stays in Android Keystore.
- Live session list grouped by workspace, with agent status and a *Needs you* section.
- Terminal: take over a pane from the phone, key row with Esc, Tab, Ctrl, arrows and paste, pinch to zoom.
- Answers to Claude Code questions and agterm asks and picks.
- Pages: markdown, HTML, images, PDF, text and logs, diffs, JSON Lines, and dev servers forwarded from the Mac.
- Notifications when a session needs you and the Mac is free.
- Light, dark and black themes; English and Russian.
- Update check: once a day the app looks for a new release and shows what changed.
