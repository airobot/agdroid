# Changelog

Every release has a section here; its text becomes the GitHub release notes and the app's update screen.
Write for people who use the app: what they can do now, what works better, what was fixed.
Every line also goes into CHANGELOG.ru.md: the release carries both, and the app shows the one in its language.

## [Unreleased]

### Added

- Review of a folder: an agent can ask about any files of a project in one review. Its questions and remarks sit on their files, pictures
  included; write notes on the lines, see the count of notes in the list, and send it all at once. A note stays on the text you saw,
  even if the file changes meanwhile. It needs agterm 0.51.0 or newer.

## [0.16.0] - 2027-01-02

### Added

- Files page: a folder opened on the Mac with `agtermctl session overlay open --folder` or File ▸ Files shows on the phone. Browse and
  filter its files, see git marks, open text, markdown, images and PDF, and turn on Diff to see what changed. Files in
  the terminal menu opens the folder the pane works in. On a tablet the list and the file are side by side. It needs agterm 0.51.0 or newer.
- Paste an image into the terminal: with a screenshot or a photo on the clipboard, the paste key copies it to the host and types its path
  at the cursor, ready for Claude Code. Text on the clipboard still goes first.
- HTML pages opened with `--js` can send events with `agterm.emit()`, as they do on the Mac. It needs agterm 0.51.0 or newer.
- Pages can use the color of the Mac's sidebar, `--agterm-sidebar-background`. If the Mac does not send it (agterm 0.50.0, or
  sharing its theme with phones is off), the page gets the background of the terminal.

### Changed

- A new version of agdroid is now offered over the session list too: with a single host the app opens there, and the offer was only
  on the hosts screen. The app also looks for a new version when you come back to it, still once a day at most.

### Fixed

- In a review, Ctrl+Enter on a hardware keyboard saves the open note even when the cursor is outside it. It used to send the whole review.
- On Android 17 the app connects to a host on the same Wi-Fi again: it now asks for access to local network devices. Without it pairing
  ended with "timed out".
- An HTML page that offers its functions with `agterm.expose()` no longer stops with an error when it opens on the phone.

## [0.15.3] - 2026-12-30

### Fixed

- While a session reconnects, its text stays bright and you can scroll, select and copy it; the new text replaces it only once it has
  arrived. The reconnecting note takes the place of the upper row of keys, so the terminal no longer changes its size on
  every drop and the agent does not print the conversation again because of it.
- After you leave a full-screen program such as vim or less that was open when the session connected, the text from before it is
  there again instead of an empty terminal.
- A wide table in a markdown page or a review scrolls sideways in place, and its words are no longer broken into pieces; the text
  around it and the notes stay in view.
- A table row with a note on it no longer moves one column to the right in a review.

## [0.15.2] - 2026-12-28

### Added

- When a host cannot be reached, its row and the session list say why in plain words: connection refused, timed out, address not
  found, no route, or no agtermctl on the host.

### Fixed

- The message about a lost connection, with its Retry button, no longer hides above the top of an open session list.
- Messages about a paired agterm-server host say "host" instead of calling it a Mac, and pairing tells how to show a code there.
- When only the half of a split you were looking at ends, the phone says that this terminal ended, not the whole session.
- The keyboard opened in a terminal closes when you go back, instead of staying over the session list.

## [0.15.1] - 2026-12-28

### Added

- Copy as paragraph in the terminal's selection menu: neighboring lines are joined with spaces, without their indents, and a blank
  line still separates paragraphs.
- Sliding on the keyboard's space bar moves the terminal's cursor left and right.

### Fixed

- Text of several lines from the keyboard, dictated or picked from its clipboard, no longer presses Enter at every line break.
- Copying several lines from the terminal keeps their line breaks: after the screen was redrawn, they could be copied as one line
  padded with spaces.
- A wide table in the Mac's panel over the terminal is no longer cut where the screen has room for it.

## [0.15.0] - 2026-12-28

### Added

- Reviews: when an agent asks you to read a document, a diff or an HTML page (`agtermctl review open`), it opens on the phone.
  Tap a line to write a note, answer the agent's questions and press Submit. Notes are saved on the Mac as you type and move
  with you between the Mac, the phone and the tablet. Needs agterm 0.50.0 on the Mac.

## [0.14.2] - 2026-12-28

### Fixed

- An HTML page laid out to the height of the screen (`100vh`) no longer collapses or shows empty.
- What you type while a page covers the terminal no longer goes into the terminal under it.
- An HTML file opened from the terminal can no longer open a connection to a site through a hint in its code.

### Changed

- Headings in Markdown pages are smaller and have no line under them, as in the iPhone app.

## [0.14.1] - 2026-12-27

### Fixed

- Scrolling up in an active session stays where you scrolled while new output arrives, and typing returns to the bottom.
- The ongoing background notification says server or hosts instead of Mac when watching an agterm-server host or multiple hosts.

## [0.14.0] - 2026-12-27

### Added

- In a split session a question from the Mac shows which pane asked, and you can go to the other pane and answer later.
- PDF pages zoom with a pinch or a double tap and stay sharp, and they have Reload after an error.
- Web pages zoom with a pinch.
- Text pages show code in color with line numbers, diffs color each file in its own language, and logs keep the colors their program wrote.
- Pages use the background color set for them on the Mac, and pages that run their own scripts can use the theme colors.

### Changed

- In the background agdroid asks a Mac that has been unreachable for a while less often, up to every 5 minutes, which saves battery. When the network returns or you open the app, it reconnects at once.
- The bar over a web page shows the page's title and under it the site you are on now, also after a link or a redirect took you to another one. Local pages show only the title.
- Pages over a terminal use the Mac's terminal theme when the Mac shares it, and a web page keeps what you typed when the theme changes.
- The commands menu is hidden while a page covers the terminal, and off until the terminal takes input.
- Text with line breaks is no longer pasted into a program that did not ask for a paste, because each line would run at once. The app says so and the text stays in the Text panel, as on the iPhone.
- The terminal cursor takes the shape set on the Mac.
- With two pages over a terminal, one tap on the terminal button shows the terminal.
- Search and the time filter no longer hide sessions that wait for you, and a found companion is listed under its parent, as on the iPhone.
- A session's or workspace's color is shown on the icon, the name or both, as chosen on the Mac.

### Fixed

- Tables in a panel the Mac shows over the terminal are drawn as tables, as on the iPhone; before, the source text was shown.
- Images from 32 to 64 MB open.
- A page that loads a very large file, such as a long video, no longer closes the app.
- HTML files without a head section look as on the Mac.
- An open terminal follows its session: a new name and a split opened or closed on the Mac show right away. When the half you are in ends, the phone stays on it and does not take the other half by itself.
- When the Mac briefly cannot give the phone one of its windows, the phone asks again; its sessions used to stay missing until the next reconnect. The host list counts such a window and says the list is incomplete.
- After you decline the fingerprint or PIN, Retry and a tap on the host ask again; before, only leaving the app and returning did. A terminal waiting for it has Retry too.
- A fingerprint window lost when the screen was recreated, for example by a new language, no longer blocks connecting for 3 minutes.
- On Android 10, declining the PIN no longer opens its screen again and again.
- A search on a text page no longer hangs when Android stops the page, and a text that keeps stopping it shows an error instead of opening again without end.
- Folders with the same name in different windows fold separately, and a folder renamed on the Mac stays folded.
- Forgetting a host also removes its notifications and what the phone remembered about it.
- Pairing asks for your fingerprint or PIN before it uses the code, so declining no longer spends it: tap again with the same code.
- When the connection drops during pairing after the Mac took the phone, pairing still completes, or the same code finishes it on the next try. A Mac that goes silent no longer leaves the screen waiting forever.
- Leaving the pairing screen stops pairing, and the host no longer opens by itself later.
- Pages of a dev server on the Mac open on phones paired before agterm allowed them: agdroid asks the Mac to update the permissions of its key. If the Mac still refuses, the page says why.
- Opening a terminal could, rarely, leave the Mac thinking the phone does not hold the pane, so its questions did not come to the phone.
- A page that lost files to a dropped connection gets them after it returns, or loads again. A page that loaded whole stays as it was, with what you typed in it.
- The panel under the session list stays in place while the phone reconnects.
- When the Mac takes a pane and gives it back at once, an unanswered question returns to the Mac, and the agent does not print its conversation again.
- Pages with their own light and dark styles follow a light theme; they always took the dark one.
- A page left open while the theme changes takes the new colors.
- With a hardware keyboard, the first space typed after returning to the app no longer leaves the terminal.
- With the app in the background, the phone lets go of the terminal: the Mac can take the pane back and gets its questions. Opening the app again returns the pane, unless it was used on the Mac meanwhile.
- A button pressed on a page while the connection is down no longer acts later, after it returns.
- Leaving a page that is still connecting no longer freezes the screen.
- A page that failed to load shows its error instead of a blank screen.
- An HTML file opened from the terminal is no longer blank.
- A new theme on the Mac or the phone no longer erases colors and the cursor shape that a program set itself, and a background set by a program fills the whole terminal.
- A touch that stops scrolling no longer opens the keyboard or a link.
- A page opened from a localhost link comes back after a lost connection.
- A page limited to one site no longer moves to another port of the same host, a form on it cannot send data to another site, and the app asks about opening a link in the browser only after a tap.
- The arrows in a diff with long lines scroll to the change.
- An open text page follows a change of theme.
- A page's own background covers the whole screen, not only its text.
- A page at `http://[::1]` opens. If another app on the phone holds the port a localhost page needs, the page takes a different port.
- A PDF too big for the phone's memory shows an error instead of closing the app.
- A slow answer from the Mac no longer reconnects a terminal that is still working.
- The terminal button and closing a page no longer freeze the app while the page waits for the network.
- After a lost connection the session list no longer goes blank for a moment, and an open question keeps the answer you started.
- "Open session" on a question opens the half of a split session that asked it.
- A second tap on a notification of the same session works, and returning to the app no longer opens the session from an old notification.
- If the window chosen for a new session is closed on the Mac, the app asks you to choose again and does not use another window.
- A snoozed session returns to the list on time, and the time left counts down, even without a connection.

## [0.13.1] - 2026-12-26

### Added

- `agterm-server` hosts now serve their session list, actions, terminal, pages and notifications, matching the iPhone app's single-catalog stream.

### Changed

- Question cards opened from the session list now work like live ask cards and the iPhone app: single-choice questions pre-select the first option when none is checked, multi-select questions allow sending with none checked, the "Other" field stays inline and auto-selects as you type (restoring your previous radio choice when cleared), buttons wrap with default and destructive styling, and expired questions stop accepting answers locally. Text inputs in ask cards no longer autocorrect or autocapitalize.

### Fixed

- A page's own reload request without `current` reloads the page shown now, as on the Mac and the iPhone; only an explicit `current: false` reloads the original page.
- The session list no longer crashes when a session outside any workspace waits for you.
- With a page open over the terminal, the keys below it no longer type into the terminal hidden under it, and a hidden page no longer takes the terminal's touches.
- After a lost connection a session that still waits for you keeps its notification; it disappeared and the next one could be 10 minutes late.
- A session left open on the phone sends notifications again once you leave the app.
- Text from the Text panel stays there when the terminal cannot take it at that moment; it was lost.
- When the network disappears without closing the connection, the app reconnects instead of waiting forever.
- When the host refuses the phone's key, the app stops and says so instead of trying again and again, which could get the phone blocked.
- The app no longer closes when a program resets a terminal color that does not exist, or when the phone runs low on memory with a page open: the page offers to reload.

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
