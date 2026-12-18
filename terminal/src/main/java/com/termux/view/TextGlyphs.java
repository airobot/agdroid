package com.termux.view;

/**
 * Added by the agdroid authors (2026).
 * <p/>
 * Symbols that Android draws from its color emoji font squeezed into one cell (⏺, which Claude Code puts before every
 * reply) or not at all (⏵⏵ of its mode line) are drawn as plain text shapes of the same meaning. Only the drawing
 * changes: the buffer, and so copied text, keeps the original characters.
 */
final class TextGlyphs {

    private TextGlyphs() {}

    /** The text-only stand-in for {@code c}, or {@code c} itself. */
    static char of(char c) {
        switch (c) {
            case '\u23FA': return '\u25CF'; // ⏺ record → ●
            case '\u23F4': return '\u25C2'; // ⏴ → ◂
            case '\u23F5': return '\u25B8'; // ⏵ → ▸
            case '\u23F6': return '\u25B4'; // ⏶ → ▴
            case '\u23F7': return '\u25BE'; // ⏷ → ▾
            case '\u23F8': return '\u2016'; // ⏸ pause → ‖
            case '\u23F9': return '\u25A0'; // ⏹ stop → ■
            default: return c;
        }
    }

    static boolean any(char[] text, int start, int count) {
        for (int i = start; i < start + count; i++) if (of(text[i]) != text[i]) return true;
        return false;
    }

    static char[] replace(char[] text, int start, int count) {
        char[] out = new char[count];
        for (int i = 0; i < count; i++) out[i] = of(text[start + i]);
        return out;
    }
}
