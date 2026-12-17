/* Added by the agdroid authors (2026) to the Termux terminal-view code; Apache License 2.0. */
package com.termux.view;

/** agdroid: как перейти от уже отправленного слова клавиатуры к новому — сколько символов стереть и что допечатать. */
public final class ComposingDiff {
    public final int erase;
    public final String append;

    private ComposingDiff(int erase, String append) { this.erase = erase; this.append = append; }

    public static ComposingDiff of(String sent, String next) {
        int prefix = 0;
        int max = Math.min(sent.length(), next.length());
        while (prefix < max && sent.charAt(prefix) == next.charAt(prefix)) prefix++;
        // не резать суррогатную пару (эмодзи) пополам
        if (prefix > 0 && Character.isHighSurrogate(next.charAt(prefix - 1))) prefix--;
        return new ComposingDiff(sent.codePointCount(prefix, sent.length()), next.substring(prefix));
    }
}
