package com.termux.view;

/**
 * Added by the agdroid authors (2026), Apache License 2.0.
 * <p/>
 * Keeps text readable when a program chose its colors for another background: agterm's programs pick theirs for the
 * Mac's dark one, and the phone draws its own palette, light or dark. Follows agterm's iPhone app
 * (ios/App/Terminal/ContrastFloor.swift).
 */
public final class ContrastFloor {
    /** WCAG AAA for body text. */
    static final double RATIO = 7.0;

    private ContrastFloor() {}

    /**
     * Returns {@code color}, or when it does not read on {@code background} the nearest shade of it that does; on a mid
     * gray, where no shade reaches the ratio, black or white. Every channel moves by the same amount, so a near-white
     * keeps its faint tint instead of turning vivid. Colors are 0xAARRGGBB; alpha is kept.
     */
    public static int raise(int color, int background) {
        if (contrast(color, background) >= RATIO) return color;
        boolean darken = contrast(0xff000000, background) > contrast(0xffffffff, background);
        int fails = 0, passes = 255;
        while (passes - fails > 1) {
            int middle = (fails + passes) / 2;
            if (contrast(shift(color, darken ? -middle : middle), background) < RATIO) fails = middle; else passes = middle;
        }
        return shift(color, darken ? -passes : passes);
    }

    /** Block elements and powerline shapes keep their color: it has to match the fill next to them. */
    public static boolean isFill(int codePoint) {
        return (codePoint >= 0x2580 && codePoint <= 0x259f) || (codePoint >= 0xe0b0 && codePoint <= 0xe0d4);
    }

    static int shift(int color, int amount) {
        int out = color & 0xff000000;
        for (int bits = 16; bits >= 0; bits -= 8) {
            int channel = Math.min(Math.max(((color >> bits) & 0xff) + amount, 0), 255);
            out |= channel << bits;
        }
        return out;
    }

    static double contrast(int first, int second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * linear((color >> 16) & 0xff) + 0.7152 * linear((color >> 8) & 0xff) + 0.0722 * linear(color & 0xff);
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
