# terminal

The terminal emulator and view from Termux (`terminal-emulator`, `terminal-view`, tag v0.118.3), Apache License 2.0 (see LICENSE).

Changes against the original:
- `TerminalSession` does not start a local process through JNI: bytes go through `RemotePty` (in agdroid, an ssh channel with a pty).
- `JNI.java` and the native code are removed.
- zmx role reports (`OSC 2 zmx-role;…`) do not become the title: they go to the `RoleListener` of `TerminalSessionClient`.
- `TerminalView` sends a keyboard's composed letters at once (`ComposingDiff`) instead of waiting for a space.
- `TerminalEmulator` takes kitty graphics commands (APC `_G`) into `KittyImages` (added): direct transmission as PNG or RGB(A), zlib or not, in chunks, placement and delete. `TerminalRenderer` draws an image over its Unicode placeholder cells (U+10EEEE, id in the text color, row and column in diacritics), as Claude Code shows images in agterm; the cells copy as blanks (`TerminalBuffer`). The phone never answers a graphics command: the Mac's terminal does. A tap on a drawn image (`TerminalRenderer.imageAt`) hands a copy of it, with the screen text from that row down and its place among the images drawn beside it (`TerminalRenderer.imageOrder`), to `TerminalViewClient.onOpenImage` (added) instead of opening the keyboard, once per touch even when mouse tracking makes the lift and the confirmed tap both handle it.
- `TerminalSession` passes a grid the pty asks to keep (`RemotePty.Sink.onGrid`, added: the pane's size on the host) to `TerminalView` before the bytes after it; the view then keeps that grid instead of fitting itself, draws it zoomed and moved (a pinch zooms, two fingers or a one-finger drag that sets off sideways move it) and maps one-finger touches, selection handles, link and image taps to the grid under them, as agterm's iPhone app does with Keep current size.
- In a split, `TerminalView.setPaneSwitch` (added) turns a drag that sets off more than twice as fast sideways as vertically into a pull toward the pane beside: past the edge of a wide kept grid, or all of it on a fitted pane. The view follows at half the pull and, on lift, `PaneSwipe` (added) decides whether to switch, as agterm's iPhone app does (#1324).
- `TerminalRenderer` raises text below a 7:1 contrast with its background (`ContrastFloor`, added), as agterm's iPhone app does, since programs pick colors for the Mac's dark background.
- `TerminalRenderer` draws the light, heavy and rounded box-drawing lines and corners (─ ━ │ ┌ ┼ ╭ …) agterm's iPhone app draws (`BoxDrawing`, added) as lines to the cell edges, so tables and frames show no gaps between rows.
- `TerminalRenderer` draws ⏺ and the other media-control symbols (`TextGlyphs`, added) as text shapes such as ●: Android would draw ⏺ from its color emoji font squeezed into a cell and has no glyph for ⏵. The buffer keeps the original characters.
- `TerminalView` scrolls history by the pixel with the finger and a fling's glide, settling on a whole row, as agterm's iPhone app does; mouse wheel and arrow-key scrolling for programs stay whole-row. `setSmoothScroll(false)` keeps the history on whole rows (agdroid's Smooth scrolling setting).
- `TerminalView` opens a web link written in the text on a tap (`TerminalLinks`, added; `TerminalViewClient.onOpenLink`) instead of showing the keyboard, and `TerminalRenderer` underlines such links. A link goes on over a wrapped row, and over the next row when it reaches the right edge, as Claude Code breaks long links itself.
- A selection that lies in one link offers Open link and Copy link (`TextSelectionCursorController`, `TerminalLinks.selected`), as agterm's iPhone app does (#1327); the selection menu has Russian strings (`values-ru`, added) and no More item, which opened the Termux app's context menu. A link ends before a comma that starts the next link; one shortened with "…", one up to the edge of the last row or one with a port above 65535 is not a link, since the part shown can name another page.
- `TerminalView` tells the keyboard the field is plain text without suggestions when `TerminalViewClient.keyboardWords` says so (added), instead of Termux's password-like field: keyboards allow swipe typing there and still do not autocorrect, as the terminal of agterm's iPhone app does.
- `TerminalView.setCursorHidden` (added) hides the cursor while the app's compose panel holds the caret, as agterm's iPhone app does.

- `TerminalView.holdPicture` and `showLive` (added) keep the drawn text, or nothing, on screen while the emulator goes on taking output; `HoldListener` hears of a new size and of a touch, scroll or key. agdroid hides a conversation printed again this way, as agterm's iPhone app does (#1422).
- A long press selects the word by Ghostty's boundaries or the whole web link (`TerminalWords`, added), without the brackets and quotes around it, and dragging before the lift adds whole words, as agterm's iPhone app does (#1424).
- `TextSelectionHandleView` keeps its window's size when it moves: drawn before the window was laid out, the handles of the first selection got a 0x0 window and stayed invisible.
- `TerminalEmulator.paste` frames bracketed paste (`\033[200~…\033[201~`) via `formatPaste` and writes it as a single atomic payload so an input-gate drop cannot leave an unclosed bracketed paste.

Each modified or added file says so in its header.
