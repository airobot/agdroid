package com.termux.view;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.WcWidth;

import java.util.ArrayList;
import java.util.List;

/**
 * Web links in the text on screen, so a tap on one opens it and the renderer underlines it.
 * <p/>
 * Added by the agdroid authors (2026). Only http and https links written as text are found. A link goes on over a row
 * the terminal wrapped, and over the next row when it reaches the right edge and that row goes on with link text after
 * its indent, as programs such as Claude Code break a long link themselves.
 */
public final class TerminalLinks {

    private TerminalLinks() {}

    /** How many rows a link or a wrapped line is followed up or down at most. */
    static final int REACH = 40;

    /** A link and the cells it covers: per piece, row, first column and the column after it. */
    public static final class Link {
        public final String url;
        final int[] pieces;

        Link(String url, int[] pieces) {
            this.url = url;
            this.pieces = pieces;
        }

        public boolean covers(int column, int row) {
            for (int i = 0; i < pieces.length; i += 3)
                if (pieces[i] == row && column >= pieces[i + 1] && column < pieces[i + 2]) return true;
            return false;
        }
    }

    /** The link under a cell, or null. */
    public static String at(TerminalBuffer screen, int columns, int rows, int column, int row) {
        int first = Math.max(row - REACH, -screen.getActiveTranscriptRows());
        int last = Math.min(row + REACH, rows - 1);
        if (row < first || row > last) return null;
        for (Link link : scan(screen, columns, rows, first, last))
            if (link.covers(column, row)) return link.url;
        return null;
    }

    /**
     * The one link a selection lies in, from its first cell to its last, or null: a selection that takes text around a
     * link, or two links, names no single address.
     */
    public static String selected(TerminalBuffer screen, int columns, int rows, int x1, int y1, int x2, int y2) {
        for (Link link : scan(screen, columns, rows, y1, y2))
            if (link.covers(x1, y1) && link.covers(x2, y2)) return link.url;
        return null;
    }

    /** The links with a cell in rows {@code from} to {@code to}, both included; reads around them as far as a link goes. */
    public static List<Link> scan(TerminalBuffer screen, int columns, int rows, int from, int to) {
        int top = -screen.getActiveTranscriptRows();
        int bottom = rows - 1;
        int start = Math.max(from, top);
        // the row above may hold the start of a link that goes on into this one
        while (start > top && start > from - REACH && reachesEdge(screen, columns, start - 1)) start--;
        int end = Math.min(to, bottom);
        while (end < bottom && end < to + REACH && reachesEdge(screen, columns, end)) end++;
        if (start > end) return new ArrayList<>();

        Text text = new Text();
        for (int row = start; row <= end; row++) {
            if (row > start && !screen.getLineWrap(row - 1)) text.add('\n', row, -1, 0);
            text.row(screen, columns, row);
        }
        List<Link> links = new ArrayList<>();
        for (Link link : find(text, columns)) {
            // a link up to the edge of the last row may go on past what the terminal holds
            int last = link.pieces.length - 3;
            if (link.pieces[last] == bottom && link.pieces[last + 2] >= columns - 1) continue;
            for (int i = 0; i < link.pieces.length; i += 3)
                if (link.pieces[i] >= from && link.pieces[i] <= to) {
                    links.add(link);
                    break;
                }
        }
        return links;
    }

    /** Whether text runs up to the last or the one before the last column of a row. */
    private static boolean reachesEdge(TerminalBuffer screen, int columns, int row) {
        if (screen.getLineWrap(row)) return true;
        TerminalRow line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
        int used = line.getSpaceUsed();
        int column = 0;
        int lastFilled = -1;
        for (int i = 0; i < used && column < columns; ) {
            char c = line.mText[i];
            int cp = Character.isHighSurrogate(c) && i + 1 < used ? Character.toCodePoint(c, line.mText[i + 1]) : c;
            int width = Math.max(WcWidth.width(cp), 0);
            if (cp != ' ' && width > 0) lastFilled = column + width - 1;
            column += width;
            i += Character.charCount(cp);
        }
        return lastFilled >= columns - 2;
    }

    /** Links in plain text, for the tests: one row each line, as wide as its longest line. */
    public static List<String> inText(String plain) {
        Text text = new Text();
        int row = 0;
        int columns = 0;
        for (String line : plain.split("\n", -1)) columns = Math.max(columns, line.length());
        for (String line : plain.split("\n", -1)) {
            if (row > 0) text.add('\n', row, -1, 0);
            for (int i = 0; i < line.length(); i++) text.add(line.charAt(i), row, i, 1);
            row++;
        }
        List<String> urls = new ArrayList<>();
        for (Link link : find(text, columns)) urls.add(link.url);
        return urls;
    }

    /** Text of rows with, for each char, the cell it came from. */
    private static final class Text {
        final StringBuilder chars = new StringBuilder();
        final List<int[]> cells = new ArrayList<>();

        void add(char c, int row, int column, int width) {
            chars.append(c);
            cells.add(new int[] { row, column, width });
        }

        void row(TerminalBuffer screen, int columns, int row) {
            TerminalRow line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            int used = line.getSpaceUsed();
            int column = 0;
            int i = 0;
            while (i < used && column < columns) {
                char c = line.mText[i];
                boolean pair = Character.isHighSurrogate(c) && i + 1 < used;
                int cp = pair ? Character.toCodePoint(c, line.mText[i + 1]) : c;
                int width = WcWidth.width(cp);
                if (width <= 0) {
                    // a combining mark stays with the char before it
                    i += pair ? 2 : 1;
                    continue;
                }
                add(pair ? '\uFFFD' : c, row, column, width);
                column += width;
                i += pair ? 2 : 1;
            }
        }
    }

    private static List<Link> find(Text text, int columns) {
        List<Link> links = new ArrayList<>();
        String s = text.chars.toString();
        int from = 0;
        while (true) {
            int start = schemeAt(s, from);
            if (start < 0) break;
            int i = start + (s.startsWith("https://", start) ? 8 : 7);
            StringBuilder url = new StringBuilder(s.substring(start, i));
            List<Integer> kept = new ArrayList<>();
            for (int k = start; k < i; k++) kept.add(k);
            while (true) {
                while (i < s.length() && isUrlChar(s.charAt(i))) {
                    // a list of links with no space after its commas: the next scheme starts a new one
                    if (s.charAt(i) == ',' && schemeAt(s, i + 1) == i + 1) break;
                    url.append(s.charAt(i));
                    kept.add(i);
                    i++;
                }
                // a link at the right edge goes on in the next row after its indent
                if (i < s.length() && s.charAt(i) == '\n' && !kept.isEmpty() && endsAtEdge(text, kept.get(kept.size() - 1), columns)) {
                    int j = i + 1;
                    while (j < s.length() && s.charAt(j) == ' ') j++;
                    if (j < s.length() && isUrlChar(s.charAt(j)) && schemeAt(s, j) != j) {
                        i = j;
                        continue;
                    }
                }
                break;
            }
            int keep = trimmed(url);
            // a link a program shortened with an ellipsis names another page, maybe another site
            boolean shortened = i < s.length() && s.charAt(i) == '\u2026' && keep == url.length();
            if (keep > (s.startsWith("https://", start) ? 8 : 7) && !shortened && portFits(url.substring(0, keep))) {
                links.add(new Link(url.substring(0, keep), pieces(text, kept.subList(0, keep))));
            }
            from = Math.max(i, start + 1);
        }
        return links;
    }

    /** False for a port no server can have: such a link is a cut or garbled one. */
    static boolean portFits(String url) {
        int host = url.indexOf("://") + 3;
        int end = host;
        while (end < url.length() && "/?#".indexOf(url.charAt(end)) < 0) end++;
        int colon = url.lastIndexOf(':', end - 1);
        if (colon < host || url.lastIndexOf(']', end - 1) > colon) return true;
        String port = url.substring(colon + 1, end);
        if (port.isEmpty() || !port.chars().allMatch(Character::isDigit)) return true;
        return port.length() <= 5 && Integer.parseInt(port) <= 65535;
    }

    private static int schemeAt(String s, int from) {
        int a = s.indexOf("http://", from);
        int b = s.indexOf("https://", from);
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    private static boolean endsAtEdge(Text text, int index, int columns) {
        int[] cell = text.cells.get(index);
        return cell[1] + cell[2] >= columns - 1;
    }

    /** Chars a link is made of; a box line or a quote ends it. */
    static boolean isUrlChar(char c) {
        if (c <= ' ' || c == 0x7F) return false;
        if (c < 0x80) return "<>\"'`{}|\\^".indexOf(c) < 0;
        return Character.isLetterOrDigit(c);
    }

    /** How much of the link is kept: no sentence punctuation after it, no closing bracket it did not open. */
    static int trimmed(CharSequence url) {
        int end = url.length();
        while (end > 0) {
            char c = url.charAt(end - 1);
            if (".,;:!?*".indexOf(c) >= 0) {
                end--;
            } else if (c == ')' && count(url, end, '(') < count(url, end, ')')) {
                end--;
            } else if (c == ']' && count(url, end, '[') < count(url, end, ']')) {
                end--;
            } else {
                break;
            }
        }
        return end;
    }

    private static int count(CharSequence s, int end, char c) {
        int n = 0;
        for (int i = 0; i < end; i++) if (s.charAt(i) == c) n++;
        return n;
    }

    private static int[] pieces(Text text, List<Integer> indexes) {
        List<int[]> out = new ArrayList<>();
        for (int index : indexes) {
            int[] cell = text.cells.get(index);
            int[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last[0] == cell[0] && last[2] == cell[1]) last[2] = cell[1] + cell[2];
            else out.add(new int[] { cell[0], cell[1], cell[1] + cell[2] });
        }
        int[] flat = new int[out.size() * 3];
        for (int i = 0; i < out.size(); i++) System.arraycopy(out.get(i), 0, flat, i * 3, 3);
        return flat;
    }
}
