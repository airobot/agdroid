/*
 * Modified by the agdroid authors (2026) from Termux terminal-emulator v0.118.3 (Apache License 2.0):
 * added writeAccepted (local write acceptance for paste/send safety) and writeReply (emulator VT protocol responses
 * separated from user typing).
 */
package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** A client which receives callbacks from events triggered by feeding input to a {@link TerminalEmulator}. */
public abstract class TerminalOutput {

    /** Write a string using the UTF-8 encoding to the terminal client. */
    public final void write(String data) {
        if (data == null) return;
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        write(bytes, 0, bytes.length);
    }

    /** Write bytes to the terminal client. */
    public abstract void write(byte[] data, int offset, int count);

    /** Write user input UTF-8 string and report whether the underlying output accepted it. */
    public final boolean writeAccepted(String data) {
        return writeAccepted(data, null);
    }

    /** Write user input UTF-8 string with an async completion callback once dequeued and flushed locally. */
    public final boolean writeAccepted(String data, RemotePty.WriteCallback callback) {
        if (data == null || data.isEmpty()) return false;
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        return writeAccepted(bytes, 0, bytes.length, callback);
    }

    /** Write user input bytes and report whether the underlying output accepted them. */
    public boolean writeAccepted(byte[] data, int offset, int count) {
        if (count <= 0) return false;
        write(data, offset, count);
        return true;
    }

    /** Write user input bytes with a completion callback once dequeued and flushed locally. */
    public boolean writeAccepted(byte[] data, int offset, int count, RemotePty.WriteCallback callback) {
        boolean ok = writeAccepted(data, offset, count);
        if (ok && callback != null) callback.onResult(RemotePty.WriteResult.WRITTEN);
        return ok;
    }

    /** Write an emulator-generated protocol reply (DA/DSR/CPR/color query) rather than user typing. */
    public final void writeReply(String data) {
        if (data == null || data.isEmpty()) return;
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        writeReply(bytes, 0, bytes.length);
    }

    /** Write emulator-generated protocol reply bytes rather than user typing. */
    public void writeReply(byte[] data, int offset, int count) {
        write(data, offset, count);
    }

    /** Notify the terminal client that the terminal title has changed. */
    public abstract void titleChanged(String oldTitle, String newTitle);

    /** Notify the terminal client that text should be copied to clipboard. */
    public abstract void onCopyTextToClipboard(String text);

    /** Notify the terminal client that text should be pasted from clipboard. */
    public abstract void onPasteTextFromClipboard();

    /** Notify the terminal client that a bell character (ASCII 7, bell, BEL, \a, ^G)) has been received. */
    public abstract void onBell();

    public abstract void onColorsChanged();

}
