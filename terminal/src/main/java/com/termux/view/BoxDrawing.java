package com.termux.view;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * Added by the agdroid authors (2026), after agterm's iPhone app (ios/App/Terminal/BoxDrawing.swift): the box-drawing
 * characters agents use for tables and frames are drawn as lines that meet at the cell edges; a font's glyphs for them
 * leave gaps between rows. Characters not listed are drawn as text.
 */
final class BoxDrawing {

    private BoxDrawing() {}

    // arms packed two bits each (0 none, 1 light, 2 heavy): up, down, left, right; ARC rounds a corner of two light arms
    private static final int UP = 0, DOWN = 2, LEFT = 4, RIGHT = 6, ARC = 1 << 8;
    private static final int FIRST = 0x2500, LAST = 0x257B;
    private static final int[] TABLE = new int[LAST - FIRST + 1];

    static {
        // each shape's light and heavy code points and its arms: up, down, left, right
        Object[][] shapes = {
            {0x2500, 0x2501, "--lr"}, {0x2502, 0x2503, "ud--"}, {0x250C, 0x250F, "-d-r"}, {0x2510, 0x2513, "-dl-"},
            {0x2514, 0x2517, "u--r"}, {0x2518, 0x251B, "u-l-"}, {0x251C, 0x2523, "ud-r"}, {0x2524, 0x252B, "udl-"},
            {0x252C, 0x2533, "-dlr"}, {0x2534, 0x253B, "u-lr"}, {0x253C, 0x254B, "udlr"}, {0x2574, 0x2578, "--l-"},
            {0x2575, 0x2579, "u---"}, {0x2576, 0x257A, "---r"}, {0x2577, 0x257B, "-d--"},
        };
        for (Object[] s : shapes) {
            String arms = (String) s[2];
            TABLE[(Integer) s[0] - FIRST] = arms(1, arms);
            TABLE[(Integer) s[1] - FIRST] = arms(2, arms);
        }
        TABLE[0x256D - FIRST] = arms(1, "-d-r") | ARC;
        TABLE[0x256E - FIRST] = arms(1, "-dl-") | ARC;
        TABLE[0x256F - FIRST] = arms(1, "u-l-") | ARC;
        TABLE[0x2570 - FIRST] = arms(1, "u--r") | ARC;
    }

    private static int arms(int weight, String arms) {
        int packed = 0;
        int[] shifts = {UP, DOWN, LEFT, RIGHT};
        for (int i = 0; i < 4; i++) if (arms.charAt(i) != '-') packed |= weight << shifts[i];
        return packed;
    }

    /** The packed arms of a box-drawing code point, or 0 for one drawn as text. */
    static int arms(int codePoint) {
        return codePoint < FIRST || codePoint > LAST ? 0 : TABLE[codePoint - FIRST];
    }

    private static int arm(int arms, int shift) {
        return (arms >> shift) & 3;
    }

    /**
     * Fills the arms inside the cell as bars without anti-aliasing, from whole-pixel centers, so a line shares exact
     * edges with its neighbors; {@code light} is the light line width in pixels.
     */
    static void draw(Canvas canvas, int arms, float left, float top, float right, float bottom, float light, Paint paint, Path path) {
        final float cx = (float) Math.floor((left + right) / 2 - light / 2);
        final float cy = (float) Math.floor((top + bottom) / 2 - light / 2);
        final boolean antiAlias = paint.isAntiAlias();
        final Paint.Style style = paint.getStyle();
        if ((arms & ARC) != 0) {
            final float mx = cx + light / 2, my = cy + light / 2;
            path.reset();
            path.moveTo(mx, arm(arms, UP) > 0 ? top : bottom);
            path.quadTo(mx, my, arm(arms, LEFT) > 0 ? left : right, my);
            paint.setAntiAlias(true);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(light);
            canvas.drawPath(path, paint);
        } else {
            final int up = arm(arms, UP), down = arm(arms, DOWN), l = arm(arms, LEFT), r = arm(arms, RIGHT);
            final float thick = Math.max(Math.max(up, down), Math.max(l, r)) * light;
            paint.setAntiAlias(false);
            paint.setStyle(Paint.Style.FILL);
            if (l > 0) canvas.drawRect(left, cy, cx + thick, cy + l * light, paint);
            if (r > 0) canvas.drawRect(cx, cy, right, cy + r * light, paint);
            if (up > 0) canvas.drawRect(cx, top, cx + up * light, cy + thick, paint);
            if (down > 0) canvas.drawRect(cx, cy, cx + down * light, bottom, paint);
        }
        paint.setAntiAlias(antiAlias);
        paint.setStyle(style);
    }
}
