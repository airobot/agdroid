/*
 * Modified by the agdroid authors (2026) from Termux terminal-view v0.118.3 (Apache License 2.0): onOpenLink, onOpenImage (with the text below the picture and its place among the pictures beside it), keyboardWords.
 */
package com.termux.view;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.termux.terminal.TerminalSession;

/**
 * The interface for communication between {@link TerminalView} and its client. It allows for getting
 * various  configuration options from the client and for sending back data to the client like logs,
 * key events, both hardware and IME (which makes it different from that available with
 * {@link View#setOnKeyListener(View.OnKeyListener)}, etc. It must be set for the
 * {@link TerminalView} through {@link TerminalView#setTerminalViewClient(TerminalViewClient)}.
 */
public interface TerminalViewClient {

    /**
     * Callback function on scale events according to {@link ScaleGestureDetector#getScaleFactor()}.
     */
    float onScale(float scale);



    /**
     * On a single tap on the terminal if terminal mouse reporting not enabled.
     */
    void onSingleTapUp(MotionEvent e);

    /** A tap on a web link in the text (added by the agdroid authors, 2026); the keyboard does not open for it. */
    default void onOpenLink(String url) {}

    /** A tap on a kitty image (added by the agdroid authors, 2026), with a copy of it; the keyboard does not open for it. */
    default void onOpenImage(android.graphics.Bitmap image) {}

    /** As onOpenImage, with the screen text from the tapped row down ([below], rows joined by newlines). */
    default void onOpenImage(android.graphics.Bitmap image, String below) { onOpenImage(image); }

    /** As onOpenImage with [below], for the [index]-th of [count] images drawn side by side, left to right. */
    default void onOpenImage(android.graphics.Bitmap image, String below, int index, int count) { onOpenImage(image, below); }

    /**
     * Whether the keyboard is told this is plain text without suggestions (added by the agdroid authors, 2026), so swipe
     * typing works while autocorrect stays off; otherwise a password-like field, where keyboards turn swipe off.
     */
    default boolean keyboardWords() { return false; }

    boolean shouldBackButtonBeMappedToEscape();

    boolean shouldEnforceCharBasedInput();

    boolean shouldUseCtrlSpaceWorkaround();

    boolean isTerminalViewSelected();



    void copyModeChanged(boolean copyMode);



    boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session);

    boolean onKeyUp(int keyCode, KeyEvent e);

    boolean onLongPress(MotionEvent event);



    boolean readControlKey();

    boolean readAltKey();

    boolean readShiftKey();

    boolean readFnKey();



    boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session);


    void onEmulatorSet();


    void logError(String tag, String message);

    void logWarn(String tag, String message);

    void logInfo(String tag, String message);

    void logDebug(String tag, String message);

    void logVerbose(String tag, String message);

    void logStackTraceWithMessage(String tag, String message, Exception e);

    void logStackTrace(String tag, Exception e);

}
