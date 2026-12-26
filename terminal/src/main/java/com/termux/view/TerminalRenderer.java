package com.termux.view;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Typeface;

import com.termux.terminal.KittyImages;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 * <p/>
 * Modified by the agdroid authors (2026): with {@link #sReadable} text too close to its background is raised to a
 * readable contrast ({@link ContrastFloor}); {@code render} fills the canvas with the emulator's effective background
 * (so retained OSC 11 backgrounds paint over the view) and can draw one extra row for history shown between rows;
 * symbols Android would draw as emoji or not at all are drawn as text shapes ({@link TextGlyphs}); web links are
 * underlined ({@link TerminalLinks}); {@link #mCursorHidden} hides the cursor and {@link TerminalEmulator#TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW}
 * draws a hollow cell outline; kitty image placeholder cells show their
 * image ({@link KittyImages}) instead of a glyph, and {@link #imageAt} finds the image drawn under a point and {@link #imageOrder} its place in a row of them; box-drawing
 * characters are drawn as lines that meet at the cell edges ({@link BoxDrawing}).
 */
public final class TerminalRenderer {

    /** Raise text that does not read on its background; set while the palette is the phone's own, not the program's. */
    public static volatile boolean sReadable = false;

    /** Hides the cursor while another editor over the terminal holds the caret. */
    boolean mCursorHidden;

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();
    private final android.graphics.Path mBoxPath = new android.graphics.Path();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];

    public TerminalRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mTypeface = typeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        render(mEmulator, canvas, topRow, mEmulator.mRows, selectionY1, selectionY2, selectionX1, selectionX2);
    }

    /** Draws {@code rows} rows from {@code topRow}: one more than the screen while history shows between rows. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow, int rows,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int endRow = topRow + rows;
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = !mCursorHidden && mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();

        canvas.drawColor(palette[reverseVideo ? TextStyle.COLOR_INDEX_FOREGROUND : TextStyle.COLOR_INDEX_BACKGROUND], PorterDuff.Mode.SRC);

        mDrawnImages.clear();
        mDrawnIds.clear();
        final java.util.List<TerminalLinks.Link> links = TerminalLinks.scan(screen, columns, mEmulator.mRows, topRow, endRow - 1);

        float heightOffset = mFontLineSpacingAndAscent;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
            }

            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();

            int kittyCells = 0;
            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            boolean lastRunFill = false;
            boolean lastRunBox = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;
                long style = lineObject.getStyle(column);
                if (!links.isEmpty() && linked(links, column, row)) style |= TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                final boolean kitty = codePoint == KittyImages.PLACEHOLDER;
                if (kitty) {
                    // the cell keeps its background; the image goes over it after the row
                    kittyCell(kittyCells++, column, style, line, currentCharIndex + charsForCodePoint, charsUsedInLine);
                    style = (style & ~0b111111111L) | TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE; // the low bits are the effects
                }

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                    currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = !kitty && Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                // a fill glyph runs apart from text of its style, so the text next to it can still be raised
                final boolean fill = ContrastFloor.isFill(codePoint);
                final boolean box = BoxDrawing.arms(codePoint) != 0;
                if (box != lastRunBox || style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch
                    || fill != lastRunFill) {
                    if (column == 0) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = false;
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true;
                        }
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection, lastRunBox);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                    lastRunFill = fill;
                    lastRunBox = box;
                }
                measuredWidthForRun += kitty ? mFontWidth * codePointWcWidth : measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    // Eat combining chars so that they are treated as part of the last non-combining code point,
                    // instead of e.g. being considered inside the cursor in the next run.
                    currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                }
            }

            final int columnWidthSinceLastRun = columns - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = false;
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true;
            }
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection, lastRunBox);
            if (kittyCells > 0) drawImages(canvas, mEmulator.getKittyImages(), kittyCells, heightOffset);
        }
    }

    // placeholder cells of the row being drawn: column, image id, row and column in the image (-1 when not written)
    private int[] mKittyColumn = new int[0], mKittyId = new int[0], mKittyRow = new int[0], mKittyCol = new int[0];
    private final android.graphics.Paint mImagePaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF mImageRect = new android.graphics.RectF();

    // parts of images drawn by the last render, in its canvas, and their image ids
    private final java.util.ArrayList<android.graphics.RectF> mDrawnImages = new java.util.ArrayList<>();
    private final java.util.ArrayList<Integer> mDrawnIds = new java.util.ArrayList<>();

    /** The id of the image the last render drew at this point of its canvas, or 0. */
    public int imageAt(float x, float y) {
        for (int i = 0; i < mDrawnImages.size(); i++) if (mDrawnImages.get(i).contains(x, y)) return mDrawnIds.get(i);
        return 0;
    }

    /**
     * Where image [id] stands among the images drawn beside it, left to right: {index, count}. Beside means the drawn
     * parts overlap it in height, as Claude Code puts the pictures of one group of reads in a row.
     */
    public int[] imageOrder(int id) {
        float top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
        for (int i = 0; i < mDrawnImages.size(); i++) if (mDrawnIds.get(i) == id) {
            top = Math.min(top, mDrawnImages.get(i).top);
            bottom = Math.max(bottom, mDrawnImages.get(i).bottom);
        }
        java.util.LinkedHashMap<Integer, Float> left = new java.util.LinkedHashMap<>();
        for (int i = 0; i < mDrawnImages.size(); i++) {
            android.graphics.RectF r = mDrawnImages.get(i);
            if (r.bottom <= top || r.top >= bottom) continue;
            Float was = left.get(mDrawnIds.get(i));
            left.put(mDrawnIds.get(i), was == null ? r.left : Math.min(was, r.left));
        }
        Float mine = left.get(id);
        if (mine == null) return new int[]{0, 1};
        int index = 0;
        for (java.util.Map.Entry<Integer, Float> e : left.entrySet())
            if (e.getValue() < mine || (e.getValue().equals(mine) && e.getKey() < id)) index++;
        return new int[]{index, left.size()};
    }

    private void kittyCell(int index, int column, long style, char[] line, int after, int end) {
        if (index >= mKittyColumn.length) {
            int size = Math.max(16, index * 2);
            mKittyColumn = java.util.Arrays.copyOf(mKittyColumn, size);
            mKittyId = java.util.Arrays.copyOf(mKittyId, size);
            mKittyRow = java.util.Arrays.copyOf(mKittyRow, size);
            mKittyCol = java.util.Arrays.copyOf(mKittyCol, size);
        }
        // the text color is the image id: 24-bit, or a 256-color index
        int color = TextStyle.decodeForeColor(style);
        int id = (color & 0xff000000) == 0xff000000 ? color & 0xffffff : (color >= 0 && color < 256 ? color : 0);
        int[] marks = {-1, -1, -1};
        for (int i = after, n = 0; i < end && n < 3; n++) {
            int codePoint = Character.codePointAt(line, i);
            int value = KittyImages.diacritic(codePoint);
            if (value < 0) break;
            marks[n] = value;
            i += Character.charCount(codePoint);
        }
        // a third diacritic is the id's high byte
        if (marks[2] >= 0) id |= marks[2] << 24;
        mKittyColumn[index] = column;
        mKittyId[index] = id;
        mKittyRow[index] = marks[0];
        mKittyCol[index] = marks[1];
    }

    private void drawImages(Canvas canvas, KittyImages images, int cells, float y) {
        final float top = y - mFontLineSpacingAndAscent + mFontAscent;
        final float cellHeight = y - top;
        // a cell without its row or column carries on from the cell to its left (kitty's rule)
        for (int i = 0; i < cells; i++) {
            boolean follows = i > 0 && mKittyColumn[i] == mKittyColumn[i - 1] + 1 && mKittyId[i] == mKittyId[i - 1];
            if (mKittyRow[i] < 0) mKittyRow[i] = follows ? mKittyRow[i - 1] : 0;
            if (mKittyCol[i] < 0) mKittyCol[i] = follows ? mKittyCol[i - 1] + 1 : 0;
        }
        int start = 0;
        while (start < cells) {
            int id = mKittyId[start], imageRow = mKittyRow[start], imageCol = mKittyCol[start];
            int end = start + 1;
            while (end < cells && mKittyColumn[end] == mKittyColumn[end - 1] + 1 && mKittyId[end] == id
                && mKittyRow[end] == imageRow && mKittyCol[end] == mKittyCol[end - 1] + 1) end++;
            KittyImages.Image image = id == 0 ? null : images.get(id);
            if (image != null && !image.bitmap.isRecycled()) {
                int bw = image.bitmap.getWidth(), bh = image.bitmap.getHeight();
                int columns = image.columns > 0 ? image.columns : (int) Math.ceil(bw / mFontWidth);
                int rows = image.rows > 0 ? image.rows : (int) Math.ceil(bh / cellHeight);
                // the image fits its grid of cells keeping its shape, centered, as kitty draws a placeholder placement
                float boxLeft = (mKittyColumn[start] - imageCol) * mFontWidth, boxTop = top - imageRow * cellHeight;
                float boxWidth = columns * mFontWidth, boxHeight = rows * cellHeight;
                float scale = Math.min(boxWidth / bw, boxHeight / bh);
                float width = bw * scale, height = bh * scale;
                mImageRect.set(boxLeft + (boxWidth - width) / 2, boxTop + (boxHeight - height) / 2,
                    boxLeft + (boxWidth + width) / 2, boxTop + (boxHeight + height) / 2);
                float clipLeft = mKittyColumn[start] * mFontWidth, clipRight = (mKittyColumn[end - 1] + 1) * mFontWidth;
                mDrawnImages.add(new android.graphics.RectF(Math.max(clipLeft, mImageRect.left), Math.max(top, mImageRect.top),
                    Math.min(clipRight, mImageRect.right), Math.min(y, mImageRect.bottom)));
                mDrawnIds.add(id);
                canvas.save();
                canvas.clipRect(clipLeft, top, clipRight, y);
                canvas.drawBitmap(image.bitmap, null, mImageRect, mImagePaint);
                canvas.restore();
            }
            start = end;
        }
    }

    private static boolean linked(java.util.List<TerminalLinks.Link> links, int column, int row) {
        for (TerminalLinks.Link link : links) if (link.covers(column, row)) return true;
        return false;
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo, boolean box) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        // text a program paints in its own background color stays hidden; compared before the palette, which may draw
        // two different colors alike
        final boolean blended = foreColor == backColor;
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        // a box run is one cell per char, drawn to the cell edges: never scaled to the font's glyph widths
        if (box && runWidthChars == runWidthColumns) mes = runWidthColumns * mFontWidth;
        else box = false;
        if (!box && TextGlyphs.any(text, startCharIndex, runWidthChars)) {
            text = TextGlyphs.replace(text, startCharIndex, runWidthChars);
            startCharIndex = 0;
            mes = mTextPaint.measureText(text, 0, runWidthChars);
        }
        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW) {
                float stroke = Math.max(1f, Math.round(mTextSize / 11f));
                float insetX = Math.min(stroke / 2f, (right - left) / 2f);
                float insetY = Math.min(stroke / 2f, cursorHeight / 2f);
                Paint.Style style = mTextPaint.getStyle();
                mTextPaint.setStyle(Paint.Style.STROKE);
                mTextPaint.setStrokeWidth(stroke);
                canvas.drawRect(left + insetX, y - cursorHeight + insetY, right - insetX, y - insetY, mTextPaint);
                mTextPaint.setStyle(style);
            } else {
                if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.;
                else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= ((right - left) * 3) / 4.;
                canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
            }
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }
            if (sReadable && !blended && !hasFill(text, startCharIndex, runWidthChars)) foreColor = ContrastFloor.raise(foreColor, backColor);

            mTextPaint.setFakeBoldText(bold);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setTextSkewX(italic ? -0.35f : 0.f);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            if (box) {
                final float top = y - mFontLineSpacingAndAscent + mFontAscent;
                final float light = Math.max(1, Math.round(mTextSize / 11f));
                for (int i = 0; i < runWidthChars; i++)
                    BoxDrawing.draw(canvas, BoxDrawing.arms(text[startCharIndex + i]), left + i * mFontWidth, top,
                        left + (i + 1) * mFontWidth, y, light, mTextPaint, mBoxPath);
            } else
            // The text alignment is the default Paint.Align.LEFT.
            canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
        }

        if (savedMatrix) canvas.restore();
    }

    private static boolean hasFill(char[] text, int start, int count) {
        for (int i = start; i < start + count; i++) if (ContrastFloor.isFill(text[i])) return true;
        return false;
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
