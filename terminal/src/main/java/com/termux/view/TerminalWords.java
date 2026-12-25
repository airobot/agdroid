package com.termux.view;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.WcWidth;

/**
 * What a long press selects: the web link under the finger, else the word.
 * <p/>
 * Added by the agdroid authors (2026), after agterm's iPhone app (#1424). A word ends where Ghostty, the Mac's terminal,
 * ends one, so the brackets and quotes around it stay out.
 */
public final class TerminalWords {

    private TerminalWords() {}

    /** Ghostty's default word boundaries. */
    private static final String BOUNDARIES = "\0 \t'\"\u2502`|:;,()[]{}<>$";

    /**
     * The cells to select at a cell, as first column and row, last column and row, both ends included. A word goes on
     * over wrapped rows; so does a link, but where a program broke a link itself only its part on this line is taken. On
     * a blank or a boundary it is that cell alone.
     */
    public static int[] at(TerminalBuffer screen, int columns, int rows, int column, int row) {
        final int top = -screen.getActiveTranscriptRows();
        row = Math.max(top, Math.min(row, rows - 1));
        column = Math.max(0, Math.min(column, columns - 1));

        for (TerminalLinks.Link link : TerminalLinks.scan(screen, columns, rows, row, row))
            if (link.covers(column, row)) return onLine(screen, link.pieces, column, row);

        int[] line = cells(screen, columns, row);
        if (boundary(line[column])) return new int[] { column, row, column, row };
        int x1 = column, y1 = row, x2 = column, y2 = row;
        int[] cells = line;
        while (true) {
            while (x1 > 0 && !boundary(cells[x1 - 1])) x1--;
            if (x1 > 0 || y1 == top || y1 <= row - TerminalLinks.REACH || !screen.getLineWrap(y1 - 1)) break;
            int[] above = cells(screen, columns, y1 - 1);
            if (boundary(above[columns - 1])) break;
            cells = above;
            y1--;
            x1 = columns - 1;
        }
        cells = line;
        while (true) {
            while (x2 < columns - 1 && !boundary(cells[x2 + 1])) x2++;
            if (x2 < columns - 1 || y2 == rows - 1 || y2 >= row + TerminalLinks.REACH || !screen.getLineWrap(y2)) break;
            int[] below = cells(screen, columns, y2 + 1);
            if (boundary(below[0])) break;
            cells = below;
            y2++;
            x2 = 0;
        }
        return new int[] { x1, y1, x2, y2 };
    }

    /** The pieces of a link around a cell that only wrapping separates. */
    private static int[] onLine(TerminalBuffer screen, int[] pieces, int column, int row) {
        int at = 0;
        while (pieces[at] != row || column < pieces[at + 1] || column >= pieces[at + 2]) at += 3;
        int first = at, last = at;
        while (first > 0 && screen.getLineWrap(pieces[first - 3])) first -= 3;
        while (last + 3 < pieces.length && screen.getLineWrap(pieces[last])) last += 3;
        return new int[] { pieces[first + 1], pieces[first], pieces[last + 2] - 1, pieces[last] };
    }

    private static boolean boundary(int codePoint) {
        return BOUNDARIES.indexOf(codePoint) >= 0;
    }

    /** The character in each column of a row; a wide one stands in both of its columns. */
    private static int[] cells(TerminalBuffer screen, int columns, int row) {
        TerminalRow line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
        int[] out = new int[columns];
        int used = line.getSpaceUsed();
        for (int i = 0, column = 0; i < used && column < columns; ) {
            char c = line.mText[i];
            int cp = Character.isHighSurrogate(c) && i + 1 < used ? Character.toCodePoint(c, line.mText[i + 1]) : c;
            for (int w = WcWidth.width(cp); w > 0 && column < columns; w--) out[column++] = cp;
            i += Character.charCount(cp);
        }
        return out;
    }
}
