/*
 * Modified by the agdroid authors (2026) from Termux terminal-emulator v0.118.3 (Apache License 2.0):
 * tracks slots set by a program through OSC 4/10/11/12 (mProgramSet), adds applyDefaults() so theme changes update
 * only untouched slots until reset, and adds resetPalette() so bare OSC 104 resets 0..255 without clearing OSC 10/11/12.
 */
package com.termux.terminal;

import android.graphics.Color;

import java.util.Arrays;

/** Current terminal colors (if different from default). */
public final class TerminalColors {

    /** Static data - a bit ugly but ok for now. */
    public static final TerminalColorScheme COLOR_SCHEME = new TerminalColorScheme();

    /**
     * The current terminal colors, which are normally set from the color theme, but may be set dynamically with the OSC
     * 4 control sequence.
     */
    public final int[] mCurrentColors = new int[TextStyle.NUM_INDEXED_COLORS];

    /** Slots overridden by a program via OSC 4/10/11/12; preserved by {@link #applyDefaults} until reset. */
    private final boolean[] mProgramSet = new boolean[TextStyle.NUM_INDEXED_COLORS];

    /** Create a new instance with default colors from the theme. */
    public TerminalColors() {
        reset();
    }

    /** Reset a particular indexed color with the default color from the color theme. */
    public void reset(int index) {
        if (index < 0 || index >= TextStyle.NUM_INDEXED_COLORS) return;
        mProgramSet[index] = false;
        mCurrentColors[index] = COLOR_SCHEME.mDefaultColors[index];
    }

    /** Reset all indexed colors with the default color from the color theme. */
    public void reset() {
        Arrays.fill(mProgramSet, false);
        System.arraycopy(COLOR_SCHEME.mDefaultColors, 0, mCurrentColors, 0, TextStyle.NUM_INDEXED_COLORS);
    }

    /** Reset the 256-color palette (0..255) to defaults, preserving dynamic fg/bg/cursor overrides (OSC 10/11/12). */
    public void resetPalette() {
        Arrays.fill(mProgramSet, 0, TextStyle.COLOR_INDEX_FOREGROUND, false);
        System.arraycopy(COLOR_SCHEME.mDefaultColors, 0, mCurrentColors, 0, TextStyle.COLOR_INDEX_FOREGROUND);
    }

    /** Refresh default colors from {@link #COLOR_SCHEME}, keeping slots set by a program (OSC 4/10/11/12). */
    public void applyDefaults() {
        applyDefaults(COLOR_SCHEME);
    }

    /** Refresh default colors from {@code scheme}, keeping slots set by a program (OSC 4/10/11/12). */
    public void applyDefaults(TerminalColorScheme scheme) {
        for (int i = 0; i < TextStyle.NUM_INDEXED_COLORS; i++) {
            if (!mProgramSet[i]) mCurrentColors[i] = scheme.mDefaultColors[i];
        }
    }

    /**
     * Parse color according to http://manpages.ubuntu.com/manpages/intrepid/man3/XQueryColor.3.html
     * <p/>
     * Highest bit is set if successful, so return value is 0xFF${R}${G}${B}. Return 0 if failed.
     */
    static int parse(String c) {
        try {
            int skipInitial, skipBetween;
            if (c.charAt(0) == '#') {
                // #RGB, #RRGGBB, #RRRGGGBBB or #RRRRGGGGBBBB. Most significant bits.
                skipInitial = 1;
                skipBetween = 0;
            } else if (c.startsWith("rgb:")) {
                // rgb:<red>/<green>/<blue> where <red>, <green>, <blue> := h | hh | hhh | hhhh. Scaled.
                skipInitial = 4;
                skipBetween = 1;
            } else {
                return 0;
            }
            int charsForColors = c.length() - skipInitial - 2 * skipBetween;
            if (charsForColors % 3 != 0) return 0; // Unequal lengths.
            int componentLength = charsForColors / 3;
            double mult = 255 / (Math.pow(2, componentLength * 4) - 1);

            int currentPosition = skipInitial;
            String rString = c.substring(currentPosition, currentPosition + componentLength);
            currentPosition += componentLength + skipBetween;
            String gString = c.substring(currentPosition, currentPosition + componentLength);
            currentPosition += componentLength + skipBetween;
            String bString = c.substring(currentPosition, currentPosition + componentLength);

            int r = (int) (Integer.parseInt(rString, 16) * mult);
            int g = (int) (Integer.parseInt(gString, 16) * mult);
            int b = (int) (Integer.parseInt(bString, 16) * mult);
            return 0xFF << 24 | r << 16 | g << 8 | b;
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            return 0;
        }
    }

    /** Try parse a color from a text parameter and into a specified index. */
    public void tryParseColor(int intoIndex, String textParameter) {
        if (intoIndex < 0 || intoIndex >= TextStyle.NUM_INDEXED_COLORS) return;
        int c = parse(textParameter);
        if (c != 0) {
            mCurrentColors[intoIndex] = c;
            mProgramSet[intoIndex] = true;
        }
    }

    /**
     * Get the perceived brightness of the color based on its RGB components.
     *
     * https://www.nbdtech.com/Blog/archive/2008/04/27/Calculating-the-Perceived-Brightness-of-a-Color.aspx
     * http://alienryderflex.com/hsp.html
     *
     * @param color The color code int.
     * @return Returns value between 0-255.
     */
    public static int getPerceivedBrightnessOfColor(int color) {
        return (int)
            Math.floor(Math.sqrt(
                Math.pow(Color.red(color), 2) * 0.241 +
                    Math.pow(Color.green(color), 2) * 0.691 +
                    Math.pow(Color.blue(color), 2) * 0.068
            ));
    }

}
